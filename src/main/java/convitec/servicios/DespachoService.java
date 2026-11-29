package convitec.servicios;

import convitec.estructuras.Cola;
import convitec.estructuras.ListaEnlazada;
import convitec.grafo.PlanificadorRutas;
import convitec.modelo.EstadoPedido;
import convitec.modelo.PasoRecorrido;
import convitec.modelo.Pedido;
import convitec.modelo.Recorrido;
import convitec.modelo.Sede;
import convitec.persistencia.AlmacenJson;
import convitec.persistencia.Config;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.LocalDateTime;

/**
 * Despachos de una única sede, sin descontar inventario ni crear ventas.
 * Los pedidos nuevos esperan la siguiente salida. La persistencia opcional reutiliza AlmacenJson.
 * En producción PedidosParaDespacho confirma las entregas con el servicio de pedidos de la sede.
 */
public class DespachoService {

    private static final String ARCHIVO_RECORRIDOS = "recorridos.json";

    /**
     * Punto de integración con el dueño de pedidos y ventas (P3).
     * pendientes() corresponde a la cola real de PedidoService y debe ser siempre la misma.
     */
    public interface FuentePedidos {
        Cola<Pedido> pendientes();

        /**
         * Confirma todo el grupo o nada: valida sede, estado y venta existente de cada ID;
         * actualiza pedido y venta con el tiempo acumulado, sin crear ventas ni tocar inventario.
         * Un rechazo deja el lote sin cambios. Si la escritura falla, UncheckedIOException
         * indica que los archivos de pedidos y ventas requieren conciliación.
         * La confirmación revalida el lote sin mantener bloqueada la cola de admisión.
         */
        boolean confirmarEntregas(String codigoSede, String[] pedidoIds, int tiempoAcumulado);
    }

    private final String codigoSede;
    private final String ubicacionSede;
    private final PlanificadorRutas planificador;
    private final FuentePedidos fuente;
    private final Cola<Pedido> cola;
    private final AlmacenJson almacen;
    private final Object candado = new Object();
    private final ListaEnlazada<Recorrido> historial = new ListaEnlazada<>();

    private boolean operando;
    private Recorrido activo;
    private ListaEnlazada<PasoRecorrido> pasos;
    private String[] idsIniciales;
    private String ubicacionActual;
    private boolean activoRegistrado;
    private boolean guardadoPendiente;
    private String motivoRevision;

    /** Modo en memoria. Una instancia por sede; no compartir su cola con otro DespachoService. */
    public DespachoService(Sede sede, PlanificadorRutas planificador, FuentePedidos fuente) {
        this(sede, planificador, fuente, null, null);
    }

    /**
     * Modo persistente. La carpeta debe corresponder al código de la sede, por ejemplo data/ALA.
     * Carga el historial sin reanudar recorridos interrumpidos ni modificar pedidos o ventas.
     * Los archivos dañados o estructuralmente inválidos impiden construir el servicio y se conservan.
     */
    public DespachoService(Sede sede, PlanificadorRutas planificador, FuentePedidos fuente,
                           String carpetaDatosSede) {
        this(sede, planificador, fuente, exigirCarpeta(carpetaDatosSede), null);
    }

    /** Inyección de AlmacenJson para simular fallos de escritura exclusivamente en pruebas. */
    DespachoService(Sede sede, PlanificadorRutas planificador, FuentePedidos fuente,
                    String carpetaDatosSede, AlmacenJson almacenPrueba) {
        if (sede == null || sede.getCodigo() == null || sede.getCodigo().isBlank()
                || planificador == null || fuente == null) {
            throw new IllegalArgumentException("El despacho necesita sede, planificador y fuente de pedidos");
        }
        // El arreglo vacío valida la ubicación sin ejecutar Dijkstra.
        planificador.seleccionar(sede.getUbicacion(), new String[0]);
        Cola<Pedido> pendientes = fuente.pendientes();
        if (pendientes == null) {
            throw new IllegalArgumentException("La fuente debe proporcionar una cola de pendientes");
        }
        this.codigoSede = sede.getCodigo();
        this.ubicacionSede = sede.getUbicacion();
        this.planificador = planificador;
        this.fuente = fuente;
        this.cola = pendientes;
        Path carpetaDatos = carpetaDatosSede == null ? null : Path.of(carpetaDatosSede).normalize();
        if (carpetaDatos != null && (carpetaDatos.getFileName() == null
                || !codigoSede.equals(carpetaDatos.getFileName().toString()))) {
            throw new IllegalArgumentException("La carpeta de datos debe terminar en " + codigoSede);
        }
        this.almacen = carpetaDatos == null ? null
                : almacenPrueba == null ? new AlmacenJson(carpetaDatos.toString()) : almacenPrueba;
        cargarRecorridos();
    }

    /** Usa la carpeta ya definida por P1 en Config, sin construir rutas de otras sedes. */
    public static DespachoService crear(Config config, PlanificadorRutas planificador, FuentePedidos fuente) {
        if (config == null) {
            throw new IllegalArgumentException("La configuración no puede ser null");
        }
        return new DespachoService(config.getSedeActual(), planificador, fuente, config.getCarpetaDatosSede());
    }

    /**
     * Inicia un recorrido si hace falta y entrega un destino del lote inicial.
     * No entrega pedidos en puntos intermedios. Devuelve null si no queda ningún destino alcanzable.
     * Un fallo de confirmación conserva ubicación, tiempos y pasos para poder reintentar.
     * @throws IllegalStateException si otra operación está despachando o la confirmación se rechaza
     */
    public PasoRecorrido siguientePaso() {
        if (!entrar()) {
            throw new IllegalStateException("Ya hay una operación de despacho en curso");
        }
        try {
            comprobarConsistencia();
            if (activo == null && !iniciar()) {
                return null;
            }
            return entregarSiguiente();
        } finally {
            salir();
        }
    }

    /**
     * Atiende una sola salida. Si hay una operación o un recorrido manual activo, no inicia otro.
     * Los nuevos pedidos y los inalcanzables permanecen en la cola para una salida posterior.
     * Tras un fallo se propaga la excepción; el recorrido puede reintentarse con siguientePaso().
     */
    public void despacharTodo() {
        if (!entrar()) {
            return;
        }
        try {
            comprobarConsistencia();
            if (activo != null || !iniciar()) {
                return;
            }
            while (activo != null) {
                if (entregarSiguiente() == null) {
                    break;
                }
            }
        } finally {
            salir();
        }
    }

    /** Copias completas para que la API no pueda modificar los recorridos internos. */
    public Recorrido[] recorridos() {
        synchronized (candado) {
            Recorrido[] originales = historial.toArray(new Recorrido[0]);
            Recorrido[] copias = new Recorrido[originales.length];
            for (int i = 0; i < originales.length; i++) {
                Recorrido original = originales[i];
                Recorrido copia = new Recorrido(original.getSede(), original.getHoraSalida());
                PasoRecorrido[] anteriores = original.getPasos();
                PasoRecorrido[] nuevos = new PasoRecorrido[anteriores.length];
                for (int j = 0; j < anteriores.length; j++) {
                    nuevos[j] = copiarPaso(anteriores[j]);
                }
                copia.setPasos(nuevos);
                copia.setTiempoTotal(original.getTiempoTotal());
                copia.setTerminado(original.isTerminado());
                copias[i] = copia;
            }
            return copias;
        }
    }

    /**
     * Permite reintentar una escritura fallida, sin repetir confirmaciones de pedidos.
     * Un historial interrumpido o contradictorio exige conciliación externa y no se sobrescribe.
     */
    public void guardarRecorridos() {
        if (!entrar()) {
            throw new IllegalStateException("Ya hay una operación de despacho en curso");
        }
        try {
            comprobarRevision();
            comprobarPedidosContraHistorial();
            comprobarRevision();
            guardarHistorial();
        } finally {
            salir();
        }
    }

    /** null si no se detectó un bloqueo; P4 puede presentar el motivo sin modificar los modelos. */
    public String getMotivoBloqueo() {
        synchronized (candado) {
            if (motivoRevision != null) {
                return motivoRevision;
            }
            return guardadoPendiente ? "Hay recorridos pendientes de guardar; se reintentará antes de despachar" : null;
        }
    }

    private boolean entrar() {
        synchronized (candado) {
            if (operando) {
                return false;
            }
            operando = true;
            return true;
        }
    }

    private void salir() {
        synchronized (candado) {
            operando = false;
        }
    }

    private boolean iniciar() {
        synchronized (cola) {
            limpiarFinalizados();
            Pedido[] candidatos = candidatos(false);
            if (candidatos.length == 0) {
                return false;
            }
            String[] ids = new String[candidatos.length];
            for (int i = 0; i < candidatos.length; i++) {
                ids[i] = candidatos[i].getId();
            }
            synchronized (candado) {
                idsIniciales = ids;
                ubicacionActual = ubicacionSede;
                pasos = new ListaEnlazada<>();
                activo = new Recorrido(codigoSede, LocalDateTime.now().toString());
                activoRegistrado = false;
            }
            return true;
        }
    }

    private PasoRecorrido entregarSiguiente() {
        Pedido[] candidatos;
        synchronized (cola) {
            limpiarFinalizados();
            candidatos = candidatos(true);
        }
        String[] destinos = new String[candidatos.length];
        for (int i = 0; i < candidatos.length; i++) {
            destinos[i] = candidatos[i].getDestino();
        }
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar(ubicacionActual, destinos);
        if (seleccion == null) {
            finalizar();
            return null;
        }

        String[] temporales = new String[candidatos.length];
        int cantidad = 0;
        for (Pedido pedido : candidatos) {
            if (seleccion.getDestino().equals(pedido.getDestino())) {
                temporales[cantidad++] = pedido.getId();
            }
        }
        String[] ids = new String[cantidad];
        for (int i = 0; i < cantidad; i++) {
            ids[i] = temporales[i];
        }
        int acumulado = Math.addExact(activo.getTiempoTotal(), seleccion.getDistancia());
        PasoRecorrido paso = new PasoRecorrido(ubicacionActual, seleccion.getDestino(),
                seleccion.getCamino(), seleccion.getDistancia(), acumulado, copiar(ids));

        // Marca durable de inicio antes de confirmar con P3. Un corte deja evidencia
        // de la operación incierta, sin inventar un paso ni una entrega completada.
        if (almacen != null && !activoRegistrado) {
            registrarActivo();
            guardarHistorial();
        }
        // La fuente confirma el grupo antes de retirar pedidos o registrar el traslado.
        try {
            if (!fuente.confirmarEntregas(codigoSede, copiar(ids), acumulado)) {
                throw new IllegalStateException("No se pudieron confirmar las entregas en " + seleccion.getDestino());
            }
        } catch (UncheckedIOException e) {
            synchronized (candado) {
                motivoRevision = "Confirmación de entrega incierta en " + seleccion.getDestino()
                        + ". Conciliar pedidos, ventas y recorridos antes de despachar";
            }
            throw e;
        }
        boolean quedanPendientes;
        synchronized (cola) {
            retirarConfirmados(ids);
            quedanPendientes = candidatos(true).length > 0;
        }
        synchronized (candado) {
            registrarActivo();
            pasos.agregar(paso);
            activo.setPasos(pasos.toArray(new PasoRecorrido[0]));
            activo.setTiempoTotal(acumulado);
            ubicacionActual = seleccion.getDestino();
        }
        if (!quedanPendientes) {
            finalizar();
        } else {
            guardarHistorial();
        }
        return copiarPaso(paso);
    }

    /** Debe llamarse con el candado de la cola tomado. Filtra sede, estado, lote e IDs repetidos. */
    private Pedido[] candidatos(boolean soloLoteInicial) {
        Pedido[] enCola = cola.toArray(new Pedido[0]);
        Pedido[] temporales = new Pedido[enCola.length];
        String[] ids = new String[enCola.length];
        int cantidad = 0;
        for (Pedido pedido : enCola) {
            if (esPendienteLocal(pedido) && !contiene(ids, cantidad, pedido.getId())
                    && (!soloLoteInicial || contiene(idsIniciales, idsIniciales.length, pedido.getId()))) {
                temporales[cantidad] = pedido;
                ids[cantidad++] = pedido.getId();
            }
        }
        Pedido[] resultado = new Pedido[cantidad];
        for (int i = 0; i < cantidad; i++) {
            resultado[i] = temporales[i];
        }
        return resultado;
    }

    private boolean esPendienteLocal(Pedido pedido) {
        return pedido != null && codigoSede.equals(pedido.getSede()) && !pedido.isMostrador()
                && pedido.getId() != null && !pedido.getId().isBlank()
                && (pedido.getEstado() == EstadoPedido.PENDIENTE || pedido.getEstado() == EstadoPedido.EN_RUTA);
    }

    /** Retira entradas terminales de la cola, nunca del historial del dueño de los pedidos. */
    private void limpiarFinalizados() {
        int cantidad = cola.tamano();
        for (int i = 0; i < cantidad; i++) {
            Pedido pedido = cola.desencolar();
            boolean finalizadoLocal = codigoSede.equals(pedido.getSede())
                    && (pedido.getEstado() == EstadoPedido.ENTREGADO || pedido.getEstado() == EstadoPedido.CANCELADO);
            if (!finalizadoLocal) {
                cola.encolar(pedido);
            }
        }
    }

    private void retirarConfirmados(String[] ids) {
        int cantidad = cola.tamano();
        for (int i = 0; i < cantidad; i++) {
            Pedido pedido = cola.desencolar();
            if (!codigoSede.equals(pedido.getSede()) || !contiene(ids, ids.length, pedido.getId())) {
                cola.encolar(pedido);
            }
        }
    }

    private void finalizar() {
        synchronized (candado) {
            activo.setTerminado(true);
            activo = null;
            pasos = null;
            idsIniciales = null;
            ubicacionActual = null;
            activoRegistrado = false;
        }
        guardarHistorial();
    }

    private void registrarActivo() {
        synchronized (candado) {
            if (!activoRegistrado) {
                historial.agregar(activo);
                activoRegistrado = true;
            }
        }
    }

    private void comprobarConsistencia() {
        comprobarRevision();
        if (guardadoPendiente) {
            guardarHistorial();
        }
        comprobarPedidosContraHistorial();
        comprobarRevision();
    }

    private void comprobarRevision() {
        synchronized (candado) {
            if (motivoRevision != null) {
                throw new IllegalStateException(motivoRevision);
            }
        }
    }

    private void guardarHistorial() {
        if (almacen == null) {
            return;
        }
        synchronized (candado) {
            guardadoPendiente = true;
        }
        // AlmacenJson reemplaza un archivo, no una transacción entre recorridos, pedidos y ventas.
        almacen.guardar(ARCHIVO_RECORRIDOS, recorridos());
        synchronized (candado) {
            guardadoPendiente = false;
        }
    }

    private void cargarRecorridos() {
        if (almacen == null) {
            return;
        }
        Recorrido[] cargados = almacen.cargarEstricto(ARCHIVO_RECORRIDOS, Recorrido[].class);
        ListaEnlazada<String> ids = new ListaEnlazada<>();
        for (Recorrido recorrido : cargados) {
            validarRecorrido(recorrido, ids);
        }
        for (Recorrido recorrido : cargados) {
            historial.agregar(recorrido);
            if (!recorrido.isTerminado()) {
                motivoRevision = "Hay un recorrido interrumpido; conciliar recorridos, pedidos y ventas antes de despachar";
            }
        }
        comprobarPedidosContraHistorial();
    }

    /** Valida coherencia histórica, sin compararla con rutas que el profesor podría haber cambiado. */
    private void validarRecorrido(Recorrido recorrido, ListaEnlazada<String> ids) {
        if (recorrido == null || !codigoSede.equals(recorrido.getSede())
                || vacio(recorrido.getHoraSalida()) || recorrido.getPasos() == null) {
            throw new IllegalStateException("Historial de recorridos inválido o de otra sede; se conserva el archivo");
        }
        long acumulado = 0;
        String anterior = null;
        for (PasoRecorrido paso : recorrido.getPasos()) {
            if (paso == null || vacio(paso.getDesde()) || vacio(paso.getHasta())
                    || paso.getCamino() == null || paso.getCamino().length == 0
                    || paso.getPedidosEntregados() == null || paso.getPedidosEntregados().length == 0
                    || paso.getMinutos() < 0) {
                throw new IllegalStateException("El historial contiene un paso inválido; se conserva el archivo");
            }
            String[] camino = paso.getCamino();
            if (!paso.getDesde().equals(camino[0]) || !paso.getHasta().equals(camino[camino.length - 1])
                    || (anterior != null && !anterior.equals(paso.getDesde()))) {
                throw new IllegalStateException("El historial contiene un camino incoherente; se conserva el archivo");
            }
            for (String lugar : camino) {
                if (vacio(lugar)) {
                    throw new IllegalStateException("El historial contiene ubicaciones vacías; se conserva el archivo");
                }
            }
            acumulado += paso.getMinutos();
            if (acumulado > Integer.MAX_VALUE || paso.getTiempoAcumulado() != acumulado) {
                throw new IllegalStateException("El historial contiene tiempos incoherentes; se conserva el archivo");
            }
            for (String id : paso.getPedidosEntregados()) {
                if (vacio(id) || ids.contiene(id)) {
                    throw new IllegalStateException("El historial contiene IDs vacíos o entregas duplicadas; se conserva el archivo");
                }
                ids.agregar(id);
            }
            anterior = paso.getHasta();
        }
        if (recorrido.getTiempoTotal() != acumulado) {
            throw new IllegalStateException("El tiempo total del historial no coincide con sus pasos; se conserva el archivo");
        }
    }

    private void comprobarPedidosContraHistorial() {
        synchronized (cola) {
            for (Pedido pedido : cola.toArray(new Pedido[0])) {
                if (esPendienteLocal(pedido) && entregaRegistrada(pedido.getId())) {
                    synchronized (candado) {
                        motivoRevision = "El pedido " + pedido.getId()
                                + " figura entregado en recorridos, pero sigue pendiente en P3; requiere conciliación";
                    }
                    return;
                }
            }
        }
    }

    private boolean entregaRegistrada(String id) {
        for (Recorrido recorrido : historial.toArray(new Recorrido[0])) {
            for (PasoRecorrido paso : recorrido.getPasos()) {
                if (contiene(paso.getPedidosEntregados(), paso.getPedidosEntregados().length, id)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean vacio(String texto) {
        return texto == null || texto.isBlank();
    }

    private static String exigirCarpeta(String carpeta) {
        if (vacio(carpeta)) {
            throw new IllegalArgumentException("Hay que indicar la carpeta de datos de la sede");
        }
        return carpeta;
    }

    private static boolean contiene(String[] arreglo, int cantidad, String valor) {
        for (int i = 0; i < cantidad; i++) {
            if (arreglo[i].equals(valor)) {
                return true;
            }
        }
        return false;
    }

    private static String[] copiar(String[] original) {
        String[] copia = new String[original.length];
        for (int i = 0; i < original.length; i++) {
            copia[i] = original[i];
        }
        return copia;
    }

    private static PasoRecorrido copiarPaso(PasoRecorrido paso) {
        return new PasoRecorrido(paso.getDesde(), paso.getHasta(), copiar(paso.getCamino()),
                paso.getMinutos(), paso.getTiempoAcumulado(), copiar(paso.getPedidosEntregados()));
    }
}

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

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * Entregas de una sede. Un recorrido sale de la sede con los pedidos pendientes de ese momento;
 * en cada paso Dijkstra elige el destino pendiente más cercano a la ubicación actual.
 * Los pedidos que llegan durante el recorrido esperan la siguiente salida.
 * Los recorridos se guardan en data/SEDE/recorridos.json después de cada paso.
 */
public class DespachoService {

    private static final String ARCHIVO_RECORRIDOS = "recorridos.json";

    /** De dónde salen los pedidos a entregar (en la aplicación, PedidoService). */
    public interface FuentePedidos {
        Cola<Pedido> pendientes();

        /** Marca los pedidos como entregados con el tiempo acumulado; false si alguno no se pudo. */
        boolean confirmarEntregas(String[] pedidoIds, int tiempoAcumulado);
    }

    private final String codigoSede;
    private final String ubicacionSede;
    private final PlanificadorRutas planificador;
    private final FuentePedidos fuente;
    private final Cola<Pedido> cola;
    private final AlmacenJson almacen;
    private final ListaEnlazada<Recorrido> historial = new ListaEnlazada<>();

    private boolean operando;
    private Recorrido activo;
    private ListaEnlazada<PasoRecorrido> pasos;
    private String[] idsIniciales;
    private String ubicacionActual;

    /** Sin archivos (pruebas). */
    public DespachoService(Sede sede, PlanificadorRutas planificador, FuentePedidos fuente) {
        this(sede, planificador, fuente, null);
    }

    /** @param carpetaDatosSede por ejemplo data/ALA; null para no guardar */
    public DespachoService(Sede sede, PlanificadorRutas planificador, FuentePedidos fuente, String carpetaDatosSede) {
        if (sede == null || sede.getCodigo() == null || sede.getCodigo().isBlank()
                || planificador == null || fuente == null || fuente.pendientes() == null) {
            throw new IllegalArgumentException("El despacho necesita sede, planificador y fuente de pedidos");
        }
        planificador.seleccionar(sede.getUbicacion(), new String[0]); // valida que la sede esté en el grafo
        this.codigoSede = sede.getCodigo();
        this.ubicacionSede = sede.getUbicacion();
        this.planificador = planificador;
        this.fuente = fuente;
        this.cola = fuente.pendientes();
        this.almacen = carpetaDatosSede == null ? null : new AlmacenJson(carpetaDatosSede);
        if (almacen != null) {
            for (Recorrido recorrido : almacen.cargar(ARCHIVO_RECORRIDOS, Recorrido[].class)) {
                if (recorrido != null && recorrido.getPasos() != null) {
                    recorrido.setTerminado(true); // uno interrumpido por un cierre no se retoma
                    historial.agregar(recorrido);
                }
            }
        }
    }

    public static DespachoService crear(Config config, PlanificadorRutas planificador, FuentePedidos fuente) {
        return new DespachoService(config.getSedeActual(), planificador, fuente, config.getCarpetaDatosSede());
    }

    /**
     * Botón "siguiente punto de entrega": inicia un recorrido si no hay uno y entrega el
     * siguiente destino. Devuelve null si no queda ningún destino alcanzable.
     */
    public PasoRecorrido siguientePaso() {
        if (!entrar()) {
            throw new IllegalStateException("Ya hay una operación de despacho en curso");
        }
        try {
            if (activo == null && !iniciar()) {
                return null;
            }
            return entregarSiguiente();
        } finally {
            salir();
        }
    }

    /** Salida automática de las 11:00 y 15:00: hace el recorrido completo. */
    public void despacharTodo() {
        if (!entrar()) {
            return;
        }
        try {
            if (activo != null || !iniciar()) {
                return;
            }
            while (activo != null && entregarSiguiente() != null) {
                // cada vuelta entrega un destino
            }
        } finally {
            salir();
        }
    }

    public synchronized Recorrido[] recorridos() {
        return historial.toArray(new Recorrido[0]);
    }

    private synchronized boolean entrar() {
        if (operando) {
            return false;
        }
        operando = true;
        return true;
    }

    private synchronized void salir() {
        operando = false;
    }

    private boolean iniciar() {
        Pedido[] candidatos;
        synchronized (cola) {
            candidatos = candidatos(false);
        }
        if (candidatos.length == 0) {
            return false;
        }
        idsIniciales = new String[candidatos.length];
        for (int i = 0; i < candidatos.length; i++) {
            idsIniciales[i] = candidatos[i].getId();
        }
        ubicacionActual = ubicacionSede;
        pasos = new ListaEnlazada<>();
        activo = new Recorrido(codigoSede, LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString());
        return true;
    }

    private PasoRecorrido entregarSiguiente() {
        Pedido[] candidatos;
        synchronized (cola) {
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

        // Se entregan todos los pedidos de ese destino en el mismo paso.
        ListaEnlazada<String> aqui = new ListaEnlazada<>();
        for (Pedido pedido : candidatos) {
            if (seleccion.getDestino().equals(pedido.getDestino())) {
                aqui.agregar(pedido.getId());
            }
        }
        String[] ids = aqui.toArray(new String[0]);
        int acumulado = Math.addExact(activo.getTiempoTotal(), seleccion.getDistancia());
        if (!fuente.confirmarEntregas(ids, acumulado)) {
            throw new IllegalStateException("No se pudieron confirmar las entregas en " + seleccion.getDestino());
        }
        PasoRecorrido paso = new PasoRecorrido(ubicacionActual, seleccion.getDestino(),
                seleccion.getCamino(), seleccion.getDistancia(), acumulado, ids);
        boolean quedan;
        synchronized (cola) {
            sacarDeLaCola(ids);
            quedan = candidatos(true).length > 0;
        }
        synchronized (this) {
            if (pasos.estaVacia()) {
                historial.agregar(activo);
            }
            pasos.agregar(paso);
            activo.setPasos(pasos.toArray(new PasoRecorrido[0]));
            activo.setTiempoTotal(acumulado);
        }
        ubicacionActual = seleccion.getDestino();
        if (quedan) {
            guardar();
        } else {
            finalizar();
        }
        return paso;
    }

    /** Pedidos de esta sede que esperan entrega, sin repetir. Con soloLoteInicial, solo los de esta salida. */
    private Pedido[] candidatos(boolean soloLoteInicial) {
        ListaEnlazada<Pedido> resultado = new ListaEnlazada<>();
        ListaEnlazada<String> vistos = new ListaEnlazada<>();
        for (Pedido pedido : cola.toArray(new Pedido[0])) {
            if (codigoSede.equals(pedido.getSede()) && !pedido.isMostrador()
                    && pedido.getEstado() == EstadoPedido.PENDIENTE && !vistos.contiene(pedido.getId())
                    && (!soloLoteInicial || contiene(idsIniciales, pedido.getId()))) {
                resultado.agregar(pedido);
                vistos.agregar(pedido.getId());
            }
        }
        return resultado.toArray(new Pedido[0]);
    }

    /** Saca de la cola los pedidos entregados y los que ya no están pendientes. */
    private void sacarDeLaCola(String[] entregados) {
        int cantidad = cola.tamano();
        for (int i = 0; i < cantidad; i++) {
            Pedido pedido = cola.desencolar();
            if (pedido.getEstado() == EstadoPedido.PENDIENTE && !contiene(entregados, pedido.getId())) {
                cola.encolar(pedido);
            }
        }
    }

    private void finalizar() {
        synchronized (this) {
            activo.setTerminado(true);
            activo = null;
        }
        guardar();
    }

    private void guardar() {
        if (almacen != null) {
            almacen.guardar(ARCHIVO_RECORRIDOS, recorridos());
        }
    }

    private static boolean contiene(String[] arreglo, String valor) {
        for (String elemento : arreglo) {
            if (elemento.equals(valor)) {
                return true;
            }
        }
        return false;
    }
}

package convitec.servicios;

import convitec.grafo.Dijkstra;
import convitec.grafo.Grafo;
import convitec.grafo.PlanificadorRutas;
import convitec.modelo.EstadoPedido;
import convitec.modelo.LineaPedido;
import convitec.modelo.PasoRecorrido;
import convitec.modelo.Pedido;
import convitec.modelo.Recorrido;
import convitec.modelo.ResultadoPedido;
import convitec.modelo.Sede;
import convitec.modelo.Venta;
import convitec.persistencia.AlmacenJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

import static convitec.servicios.Datos.ALA;
import static convitec.servicios.Datos.LIB;
import static convitec.servicios.Datos.SJO;
import static org.junit.jupiter.api.Assertions.*;

/** P1, P2 y P3 reales en cuatro sedes locales, con transporte en memoria y datos temporales. */
class DespachoIntegracionTest {
    @TempDir Path temporal;
    private final Grafo grafo = Grafo.cargar("config/rutas.json");
    private final Sede[] sedes = Datos.sedes();
    private final PedidoService[] pedidos = new PedidoService[sedes.length];
    private final InventarioService[] inventarios = new InventarioService[sedes.length];
    private final DespachoService[] despachos = new DespachoService[sedes.length];
    private final AlmacenDePrueba[] almacenes = new AlmacenDePrueba[sedes.length];
    private BusMemoria bus;

    @BeforeEach
    void levantarSedes() throws Exception {
        bus = new BusMemoria();
        for (int i = 0; i < sedes.length; i++) {
            String carpeta = temporal.resolve(sedes[i].getCodigo()).toString();
            BusMemoria.Extremo canal = bus.conectar(sedes[i].getCodigo());
            almacenes[i] = new AlmacenDePrueba(carpeta);
            inventarios[i] = new InventarioService(sedes, i, Datos.productos(), canal, almacenes[i]);
            pedidos[i] = new PedidoService(inventarios[i], canal,
                    Dijkstra.calcular(grafo, sedes[i].getUbicacion())::alcanzable,
                    almacenes[i], PedidoService.ESPERA_RESERVAS_MS);
            despachos[i] = new DespachoService(sedes[i], new PlanificadorRutas(grafo),
                    new PedidosParaDespacho(pedidos[i]), carpeta);
        }
        for (int i = 0; i < sedes.length; i++) {
            inventarios[i].iniciar();
            pedidos[i].iniciar();
        }
        bus.sincronizar();
    }

    @AfterEach
    void cerrar() {
        bus.cerrar();
    }

    @Test
    void agrupaCuatroPedidosEnTresVisitasYConservaLaSalidaAlReiniciar() throws Exception {
        Pedido primero = aceptar(ALA, "Heredia", "P01", 1);
        Pedido segundo = aceptar(ALA, "Orotina", "P01", 1);
        Pedido tercero = aceptar(ALA, "Turrialba", "P01", 1);
        Pedido cuarto = aceptar(ALA, "Heredia", "P01", 1);
        assertEquals(11, inventarios[ALA].existencia("P01", ALA));

        despachos[ALA].despacharTodo();
        Recorrido recorrido = despachos[ALA].recorridos()[0];
        assertTrue(recorrido.isTerminado());
        PasoRecorrido[] pasos = recorrido.getPasos();
        assertEquals(3, pasos.length);
        comprobarTramo(pasos[0], new String[]{"Alajuela", "Heredia"}, 20, 20, primero.getId(), cuarto.getId());
        comprobarTramo(pasos[1], new String[]{"Heredia", "Alajuela", "Orotina"}, 75, 95, segundo.getId());
        comprobarTramo(pasos[2], new String[]{"Orotina", "Alajuela", "San José", "Cartago", "Paraíso", "Turrialba"},
                195, 290, tercero.getId());
        assertEquals(290, recorrido.getTiempoTotal());

        bus.sincronizar();
        cerrar();
        levantarSedes();
        assertEquals(1, despachos[ALA].recorridos().length);
        assertEquals(290, despachos[ALA].recorridos()[0].getTiempoTotal());
        assertEquals(0, pedidos[ALA].pendientesArreglo().length);
        int[] tiempos = {20, 95, 290, 20};
        Venta[] ventas = pedidos[ALA].ventas();
        Pedido[] historial = pedidos[ALA].pedidos();
        assertEquals(4, ventas.length);
        assertEquals(4, historial.length);
        for (int i = 0; i < tiempos.length; i++) {
            assertEquals(EstadoPedido.ENTREGADO, historial[i].getEstado());
            assertEquals(tiempos[i], historial[i].getTiempoTraslado());
            assertEquals(historial[i].getId(), ventas[i].getPedidoId());
            assertEquals(tiempos[i], ventas[i].getTiempoEntrega());
        }
        assertEquals(11, inventarios[ALA].existencia("P01", ALA));
        aceptar(ALA, "Heredia", "P01", 1);
        despachos[ALA].despacharTodo();
        assertEquals(2, despachos[ALA].recorridos().length);
        assertEquals("Alajuela", despachos[ALA].recorridos()[1].getPasos()[0].getDesde());
    }

    @Test
    void liberiaEntregaEnCanasConUnidadesDeSanJoseYAportaUnidadesAAlajuela() throws Exception {
        // LIB tiene 10 unidades de P03 y SJO aporta las dos que faltan.
        Pedido pedido = aceptar(LIB, "Cañas", "P03", 12);
        assertArrayEquals(new String[]{"LIB", "SJO"}, pedido.getSedesParticipantes());
        PasoRecorrido paso = despachos[LIB].siguientePaso();
        comprobarTramo(paso, new String[]{"Liberia", "Cañas"}, 65, 65, pedido.getId());
        bus.sincronizar();
        assertEquals(23, inventarios[LIB].existencia("P03", SJO));
        assertEquals(0, inventarios[SJO].existencia("P03", LIB));
        // ALA tiene 15 unidades de P01. SJO aporta 30 y LIB aporta la última.
        Pedido pedidoEnAlajuela = aceptar(ALA, "Heredia", "P01", 46);
        assertArrayEquals(new String[]{"ALA", "SJO", "LIB"}, pedidoEnAlajuela.getSedesParticipantes());
        despachos[ALA].despacharTodo();
        bus.sincronizar();
        assertEquals(19, inventarios[ALA].existencia("P01", LIB));
        assertEquals(19, inventarios[LIB].existencia("P01", LIB));
        assertEquals(0, inventarios[LIB].reservas().length);
    }

    @Test
    void rutasInalcanzablesLiberanReservasLocalesYRemotasEnAmbosSentidos() throws Exception {
        // LIB (10) y SJO (25) son las únicas proveedoras necesarias para estos dos pedidos.
        rechazarPorRuta(LIB, "San José", 12);
        rechazarPorRuta(SJO, "Cañas", 26);
    }

    @Test
    void rechazaLotesInvalidosSinCambiarPedidosNiVentas() {
        Pedido primero = aceptar(ALA, "Heredia", "P01", 1);
        Pedido segundo = aceptar(ALA, "Heredia", "P01", 1);
        PedidosParaDespacho fuente = new PedidosParaDespacho(pedidos[ALA]);
        assertFalse(fuente.confirmarEntregas("ALA", new String[]{primero.getId(), "ausente"}, 20));
        assertFalse(fuente.confirmarEntregas("ALA", new String[]{primero.getId(), primero.getId()}, 20));
        assertFalse(fuente.confirmarEntregas("LIB", new String[]{primero.getId()}, 20));
        segundo.cancelar("Cancelación antes de confirmar el lote");
        assertFalse(fuente.confirmarEntregas("ALA", new String[]{primero.getId(), segundo.getId()}, 20));
        assertEquals(EstadoPedido.PENDIENTE, primero.getEstado());
        assertEquals(EstadoPedido.CANCELADO, segundo.getEstado());
        for (Venta venta : pedidos[ALA].ventas()) {
            assertEquals(0, venta.getTiempoEntrega());
        }
    }

    @Test
    void unHistorialDeVentasIncompletoODuplicadoImpideConfirmarElLote() throws Exception {
        String primero = aceptar(ALA, "Heredia", "P01", 1).getId();
        String segundo = aceptar(ALA, "Heredia", "P01", 1).getId();
        Venta ventaRepetida = pedidos[ALA].ventas()[0];
        bus.sincronizar();
        cerrar();
        almacenes[ALA].guardar(PedidoService.ARCHIVO_VENTAS, new Venta[]{ventaRepetida, ventaRepetida});
        levantarSedes();

        PedidosParaDespacho fuente = new PedidosParaDespacho(pedidos[ALA]);
        assertFalse(fuente.confirmarEntregas("ALA", new String[]{primero}, 20));
        assertFalse(fuente.confirmarEntregas("ALA", new String[]{segundo}, 20));
        assertEquals(2, pedidos[ALA].pendientesArreglo().length);
        for (Pedido pedido : pedidos[ALA].pedidos()) {
            assertEquals(EstadoPedido.PENDIENTE, pedido.getEstado());
        }
        assertEquals(2, pedidos[ALA].ventas().length);
    }

    @Test
    void falloAlGuardarVentasRevierteLaMemoriaYBloqueaElRecorridoIncierto() throws Exception {
        Pedido primero = aceptar(ALA, "Heredia", "P01", 1);
        Pedido segundo = aceptar(ALA, "Heredia", "P01", 1);
        almacenes[ALA].fallarVentas = true; // la escritura anterior de pedidos.json sí termina
        assertThrows(UncheckedIOException.class, despachos[ALA]::siguientePaso);
        assertEquals(EstadoPedido.PENDIENTE, primero.getEstado());
        assertEquals(EstadoPedido.PENDIENTE, segundo.getEstado());
        assertEquals(0, pedidos[ALA].ventas()[0].getTiempoEntrega());
        assertEquals(0, despachos[ALA].recorridos()[0].getPasos().length);
        assertNotNull(despachos[ALA].getMotivoBloqueo());
        almacenes[ALA].fallarVentas = false;
        assertThrows(IllegalStateException.class, despachos[ALA]::siguientePaso);
        bus.sincronizar();
        cerrar();
        levantarSedes();
        assertEquals(EstadoPedido.ENTREGADO, pedidos[ALA].pedidos()[0].getEstado());
        assertEquals(0, pedidos[ALA].ventas()[0].getTiempoEntrega());
        assertThrows(IllegalStateException.class, despachos[ALA]::despacharTodo);
        assertFalse(despachos[ALA].recorridos()[0].isTerminado());
    }

    private void rechazarPorRuta(int sede, String destino, int cantidad) throws Exception {
        ResultadoPedido resultado = registrar(sede, destino, "P03", cantidad);
        assertFalse(resultado.isOk());
        assertTrue(resultado.getMensaje().contains("No hay ruta"), resultado.getMensaje());
        assertEquals(EstadoPedido.CANCELADO, resultado.getPedido().getEstado());
        bus.sincronizar();
        for (int i = 0; i < sedes.length; i++) {
            assertEquals(0, inventarios[i].reservas().length);
            assertEquals(10, inventarios[i].existencia("P03", LIB));
            assertEquals(25, inventarios[i].existencia("P03", SJO));
        }
        assertEquals(0, pedidos[sede].ventas().length);
        assertEquals(0, pedidos[sede].pendientesArreglo().length);
        assertNull(despachos[sede].siguientePaso());
    }

    private Pedido aceptar(int sede, String destino, String codigo, int cantidad) {
        ResultadoPedido resultado = registrar(sede, destino, codigo, cantidad);
        assertTrue(resultado.isOk(), resultado.getMensaje());
        return resultado.getPedido();
    }

    private ResultadoPedido registrar(int sede, String destino, String codigo, int cantidad) {
        return pedidos[sede].registrar(destino, false, new LineaPedido[]{new LineaPedido(codigo, cantidad)});
    }

    private static void comprobarTramo(PasoRecorrido paso, String[] camino, int minutos, int acumulado, String... ids) {
        assertArrayEquals(camino, paso.getCamino());
        assertEquals(camino[0], paso.getDesde());
        assertEquals(camino[camino.length - 1], paso.getHasta());
        assertEquals(minutos, paso.getMinutos());
        assertEquals(acumulado, paso.getTiempoAcumulado());
        assertArrayEquals(ids, paso.getPedidosEntregados());
    }

    private static final class AlmacenDePrueba extends AlmacenJson {
        boolean fallarVentas;

        AlmacenDePrueba(String carpeta) {
            super(carpeta);
        }

        @Override
        public <T> void guardar(String archivo, T[] datos) {
            if (fallarVentas && PedidoService.ARCHIVO_VENTAS.equals(archivo)) {
                throw new UncheckedIOException(new IOException("Escritura de ventas interrumpida"));
            }
            super.guardar(archivo, datos);
        }
    }
}

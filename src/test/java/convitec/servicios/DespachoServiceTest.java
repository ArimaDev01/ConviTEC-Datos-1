package convitec.servicios;

import convitec.estructuras.Cola;
import convitec.estructuras.ListaEnlazada;
import convitec.grafo.Grafo;
import convitec.grafo.PlanificadorRutas;
import convitec.modelo.EstadoPedido;
import convitec.modelo.LineaPedido;
import convitec.modelo.PasoRecorrido;
import convitec.modelo.Pedido;
import convitec.modelo.Recorrido;
import convitec.modelo.Sede;
import convitec.modelo.Venta;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DespachoServiceTest {

    @TempDir
    Path temporales;

    private FuenteMemoria fuente;
    private DespachoService despacho;

    @BeforeEach
    void crearDespacho() {
        fuente = new FuenteMemoria();
        Grafo grafo = Grafo.cargar(Path.of("config", "rutas.json").toString());
        despacho = new DespachoService(sede(), new PlanificadorRutas(grafo), fuente);
    }

    private Sede sede() {
        return new Sede("ALA", "Alajuela", "Alajuela", 7002);
    }

    private void comprobarEntrega(Pedido pedido, int acumulado) {
        assertEquals(EstadoPedido.ENTREGADO, pedido.getEstado());
        assertEquals(acumulado, pedido.getTiempoTraslado());
        assertEquals(acumulado, fuente.ventaDe(pedido.getId()).getTiempoEntrega());
    }

    @Test
    void entregaUnPedidoActualizaLaVentaExistenteYNoRegresaALaSede() {
        Pedido pedido = fuente.registrar("ALA-1", "Heredia");
        Venta ventaOriginal = fuente.ventaDe(pedido.getId());
        PasoRecorrido paso = despacho.siguientePaso();
        assertNotNull(paso);
        assertEquals("Alajuela", paso.getDesde());
        assertEquals("Heredia", paso.getHasta());
        assertEquals(20, paso.getMinutos());
        assertEquals(20, paso.getTiempoAcumulado());
        assertArrayEquals(new String[]{"Alajuela", "Heredia"}, paso.getCamino());
        assertArrayEquals(new String[]{"ALA-1"}, paso.getPedidosEntregados());
        comprobarEntrega(pedido, 20);
        assertSame(ventaOriginal, fuente.ventaDe(pedido.getId()));
        assertTrue(fuente.cola.estaVacia());
        Recorrido recorrido = despacho.recorridos()[0];
        assertEquals("ALA", recorrido.getSede());
        assertNotNull(recorrido.getHoraSalida());
        assertEquals(1, recorrido.getPasos().length);
        assertEquals(20, recorrido.getTiempoTotal());
        assertTrue(recorrido.isTerminado());
    }

    @Test
    void variosDestinosSeEntreganEnOrdenDeCercaniaConTiempoAcumulado() {
        Pedido turrialba = fuente.registrar("ALA-1", "Turrialba");
        Pedido orotina = fuente.registrar("ALA-2", "Orotina");
        Pedido heredia = fuente.registrar("ALA-3", "Heredia");
        despacho.despacharTodo();
        Recorrido recorrido = despacho.recorridos()[0];
        PasoRecorrido[] pasos = recorrido.getPasos();
        assertEquals(3, pasos.length);
        assertEquals("Heredia", pasos[0].getHasta());
        assertEquals("Orotina", pasos[1].getHasta());
        assertEquals("Turrialba", pasos[2].getHasta());
        assertEquals(20, pasos[0].getMinutos());
        assertEquals(75, pasos[1].getMinutos());
        assertEquals(195, pasos[2].getMinutos());
        assertEquals(20, pasos[0].getTiempoAcumulado());
        assertEquals(95, pasos[1].getTiempoAcumulado());
        assertEquals(290, pasos[2].getTiempoAcumulado());
        assertEquals(290, recorrido.getTiempoTotal());
        assertTrue(recorrido.isTerminado());
        comprobarEntrega(heredia, 20);
        comprobarEntrega(orotina, 95);
        comprobarEntrega(turrialba, 290);
    }

    @Test
    void todosLosPedidosDelMismoDestinoSeConfirmanEnUnSoloPaso() {
        Pedido primero = fuente.registrar("ALA-1", "Heredia");
        Pedido segundo = fuente.registrar("ALA-2", "Heredia");
        Pedido tercero = fuente.registrar("ALA-3", "Heredia");
        despacho.despacharTodo();
        assertEquals(1, fuente.gruposConfirmados);
        assertEquals(3, fuente.entregasConfirmadas);
        assertArrayEquals(new String[]{"ALA-1", "ALA-2", "ALA-3"},
                despacho.recorridos()[0].getPasos()[0].getPedidosEntregados());
        comprobarEntrega(primero, 20);
        comprobarEntrega(segundo, 20);
        comprobarEntrega(tercero, 20);
    }

    @Test
    void colaVaciaNoGeneraRecorridos() {
        assertNull(despacho.siguientePaso());
        despacho.despacharTodo();
        assertEquals(0, despacho.recorridos().length);
        assertEquals(0, fuente.gruposConfirmados);
    }

    @Test
    void destinosInalcanzablesPermanecenPendientesSinCiclosInfinitos() {
        Pedido pedido = fuente.registrar("ALA-1", "Liberia");
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            despacho.despacharTodo();
            despacho.despacharTodo();
        });
        assertEquals(EstadoPedido.PENDIENTE, pedido.getEstado());
        assertEquals(1, fuente.cola.tamano());
        assertEquals(0, fuente.ventaDe(pedido.getId()).getTiempoEntrega());
        assertEquals(0, despacho.recorridos().length);
    }

    @Test
    void entregaLosAlcanzablesYFinalizaAunqueQuedenInalcanzables() {
        Pedido liberia = fuente.registrar("ALA-1", "Liberia");
        Pedido heredia = fuente.registrar("ALA-2", "Heredia");
        despacho.despacharTodo();
        comprobarEntrega(heredia, 20);
        assertEquals(EstadoPedido.PENDIENTE, liberia.getEstado());
        assertEquals(1, fuente.cola.tamano());
        assertSame(liberia, fuente.cola.verFrente());
        assertEquals(1, despacho.recorridos()[0].getPasos().length);
        assertTrue(despacho.recorridos()[0].isTerminado());
    }

    @Test
    void entregadosYCanceladosNoSeEntreganOtraVezNiSeBorranDelHistorial() {
        Pedido entregado = fuente.registrar("ALA-1", "Heredia");
        entregado.setEstado(EstadoPedido.ENTREGADO);
        entregado.setTiempoTraslado(99);
        fuente.ventaDe(entregado.getId()).setTiempoEntrega(99);
        Pedido cancelado = fuente.registrar("ALA-2", "Cartago");
        cancelado.cancelar("Cancelación de prueba");
        Pedido pendiente = fuente.registrar("ALA-3", "Heredia");
        despacho.despacharTodo();
        assertEquals(3, fuente.historial.tamano());
        assertEquals(EstadoPedido.CANCELADO, cancelado.getEstado());
        comprobarEntrega(entregado, 99);
        comprobarEntrega(pendiente, 20);
        assertEquals(1, fuente.entregasConfirmadas);
        assertTrue(fuente.cola.estaVacia());
    }

    @Test
    void unaEntradaDuplicadaEnLaColaNoDuplicaLaEntrega() {
        Pedido pedido = fuente.registrar("ALA-1", "Heredia");
        fuente.cola.encolar(pedido);
        despacho.despacharTodo();
        comprobarEntrega(pedido, 20);
        assertEquals(1, fuente.entregasConfirmadas);
        assertArrayEquals(new String[]{"ALA-1"}, despacho.recorridos()[0].getPasos()[0].getPedidosEntregados());
        assertTrue(fuente.cola.estaVacia());
    }

    @Test
    void noModificaPedidosDeOtraSede() {
        Pedido extranjero = fuente.registrar("LIM-1", "Heredia", "LIM", false);
        Pedido local = fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        comprobarEntrega(local, 20);
        assertEquals(EstadoPedido.PENDIENTE, extranjero.getEstado());
        assertEquals(0, fuente.ventaDe(extranjero.getId()).getTiempoEntrega());
        assertSame(extranjero, fuente.cola.verFrente());
    }

    @Test
    void unaVentaDeMostradorNoGeneraUnaEntregaDeReparto() {
        Pedido pedido = fuente.registrar("ALA-1", "Alajuela", "ALA", true);
        pedido.setEstado(EstadoPedido.ENTREGADO);
        despacho.despacharTodo();
        comprobarEntrega(pedido, 0);
        assertEquals(0, fuente.entregasConfirmadas);
        assertEquals(0, despacho.recorridos().length);
    }

    @Test
    void entregaEnLaUbicacionActualConservaElTramoCero() {
        Pedido heredia = fuente.registrar("ALA-1", "Heredia");
        Pedido local = fuente.registrar("ALA-2", "Alajuela");
        PasoRecorrido primero = despacho.siguientePaso();
        assertNotNull(primero);
        assertEquals("Alajuela", primero.getHasta());
        assertEquals(0, primero.getMinutos());
        assertArrayEquals(new String[]{"Alajuela"}, primero.getCamino());
        comprobarEntrega(local, 0);
        assertEquals(EstadoPedido.PENDIENTE, heredia.getEstado());
        PasoRecorrido segundo = despacho.siguientePaso();
        assertNotNull(segundo);
        assertEquals(20, segundo.getTiempoAcumulado());
        comprobarEntrega(heredia, 20);
    }

    @Test
    void noCreaVentasNiDescuentaInventarioUnaSegundaVez() {
        fuente.registrar("ALA-1", "Heredia");
        fuente.registrar("ALA-2", "Cartago");
        Venta[] ventasOriginales = fuente.ventas.toArray(new Venta[0]);
        int existenciaConfirmada = fuente.existencia;
        int descuentosConfirmados = fuente.descuentos;
        despacho.despacharTodo();
        despacho.despacharTodo();
        assertEquals(2, fuente.ventas.tamano());
        assertSame(ventasOriginales[0], fuente.ventas.obtener(0));
        assertSame(ventasOriginales[1], fuente.ventas.obtener(1));
        assertEquals(existenciaConfirmada, fuente.existencia);
        assertEquals(descuentosConfirmados, fuente.descuentos);
        assertEquals(2, fuente.entregasConfirmadas);
    }

    @Test
    void unNuevoRecorridoReiniciaLaUbicacionYElTiempoEnLaSede() {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        Pedido cartago = fuente.registrar("ALA-2", "Cartago");
        despacho.despacharTodo();
        Recorrido[] recorridos = despacho.recorridos();
        assertEquals(2, recorridos.length);
        assertEquals(20, recorridos[0].getTiempoTotal());
        assertEquals("Alajuela", recorridos[1].getPasos()[0].getDesde());
        assertEquals(80, recorridos[1].getTiempoTotal());
        comprobarEntrega(cartago, 80);
    }

    @Test
    void pedidosNuevosDuranteUnRecorridoEsperanLaSiguienteSalida() {
        fuente.registrar("ALA-1", "Heredia");
        fuente.registrar("ALA-2", "Orotina");
        assertNotNull(despacho.siguientePaso());
        Pedido nuevo = fuente.registrar("ALA-3", "Cartago");
        assertNotNull(despacho.siguientePaso());
        assertEquals(EstadoPedido.PENDIENTE, nuevo.getEstado());
        assertEquals(95, despacho.recorridos()[0].getTiempoTotal());
        assertTrue(despacho.recorridos()[0].isTerminado());
        despacho.despacharTodo();
        assertEquals(2, despacho.recorridos().length);
        comprobarEntrega(nuevo, 80);
    }

    @Test
    void noEntregaUnPedidoNuevoPorPasarPorSuUbicacionIntermedia() {
        fuente.registrar("ALA-1", "Paraíso");
        Pedido[] nuevo = new Pedido[1];
        fuente.alConfirmar = () -> nuevo[0] = fuente.registrar("ALA-2", "San José");
        despacho.despacharTodo();
        PasoRecorrido paso = despacho.recorridos()[0].getPasos()[0];
        assertArrayEquals(new String[]{"Alajuela", "San José", "Cartago", "Paraíso"}, paso.getCamino());
        assertArrayEquals(new String[]{"ALA-1"}, paso.getPedidosEntregados());
        assertEquals(EstadoPedido.PENDIENTE, nuevo[0].getEstado());
        assertSame(nuevo[0], fuente.cola.verFrente());
        assertEquals(1, fuente.entregasConfirmadas);
    }

    @Test
    void despacharTodoNoIniciaOtroRecorridoSiHayUnoManualActivo() {
        fuente.registrar("ALA-1", "Heredia");
        Pedido orotina = fuente.registrar("ALA-2", "Orotina");
        assertNotNull(despacho.siguientePaso());
        despacho.despacharTodo();
        assertEquals(EstadoPedido.PENDIENTE, orotina.getEstado());
        assertEquals(1, despacho.recorridos()[0].getPasos().length);
        assertFalse(despacho.recorridos()[0].isTerminado());
        assertNotNull(despacho.siguientePaso());
        comprobarEntrega(orotina, 95);
    }

    @Test
    void confirmacionRechazadaNoRetiraPedidosNiRegistraUnTraslado() {
        Pedido pedido = fuente.registrar("ALA-1", "Heredia");
        fuente.rechazar = true;
        assertThrows(IllegalStateException.class, () -> despacho.siguientePaso());
        assertEquals(EstadoPedido.PENDIENTE, pedido.getEstado());
        assertEquals(0, fuente.ventaDe(pedido.getId()).getTiempoEntrega());
        assertSame(pedido, fuente.cola.verFrente());
        assertEquals(0, despacho.recorridos().length);
        fuente.rechazar = false;
        PasoRecorrido reintento = despacho.siguientePaso();
        assertNotNull(reintento);
        assertEquals("Alajuela", reintento.getDesde());
        comprobarEntrega(pedido, 20);
    }

    @Test
    void excepcionDelConfirmadorPermiteReintentarSinEntregasFalsas() {
        Pedido pedido = fuente.registrar("ALA-1", "Heredia");
        fuente.fallar = true;
        assertThrows(IllegalStateException.class, () -> despacho.despacharTodo());
        assertEquals(EstadoPedido.PENDIENTE, pedido.getEstado());
        assertEquals(0, despacho.recorridos().length);
        assertEquals(1, fuente.cola.tamano());
        fuente.fallar = false;
        assertNotNull(despacho.siguientePaso());
        comprobarEntrega(pedido, 20);
        assertEquals(1, fuente.entregasConfirmadas);
    }

    @Test
    void unaVentaFaltanteImpideConfirmarParcialmenteUnGrupo() {
        Pedido primero = fuente.registrar("ALA-1", "Heredia");
        Pedido segundo = fuente.registrar("ALA-2", "Heredia");
        fuente.ventas.eliminar(fuente.ventaDe(segundo.getId()));
        assertThrows(IllegalStateException.class, () -> despacho.siguientePaso());
        assertEquals(EstadoPedido.PENDIENTE, primero.getEstado());
        assertEquals(EstadoPedido.PENDIENTE, segundo.getEstado());
        assertEquals(0, fuente.ventaDe(primero.getId()).getTiempoEntrega());
        assertEquals(2, fuente.cola.tamano());
        assertEquals(0, despacho.recorridos().length);
    }

    @Test
    void falloEnElSegundoPasoNoAcumulaTiempoNiCambiaLaUbicacion() {
        fuente.registrar("ALA-1", "Heredia");
        Pedido orotina = fuente.registrar("ALA-2", "Orotina");
        assertNotNull(despacho.siguientePaso());
        fuente.fallar = true;
        assertThrows(IllegalStateException.class, () -> despacho.siguientePaso());
        assertEquals(EstadoPedido.PENDIENTE, orotina.getEstado());
        assertEquals(20, despacho.recorridos()[0].getTiempoTotal());
        assertEquals(1, despacho.recorridos()[0].getPasos().length);
        fuente.fallar = false;
        PasoRecorrido reintento = despacho.siguientePaso();
        assertNotNull(reintento);
        assertEquals("Heredia", reintento.getDesde());
        assertEquals(75, reintento.getMinutos());
        comprobarEntrega(orotina, 95);
    }

    @Test
    void despachoManualYAutomaticoSimultaneosNoDuplicanEntregas() throws InterruptedException {
        fuente.registrar("ALA-1", "Heredia");
        fuente.registrar("ALA-2", "Orotina");
        fuente.entro = new CountDownLatch(1);
        fuente.continuar = new CountDownLatch(1);
        Throwable[] error = new Throwable[1];
        Thread automatico = new Thread(() -> {
            try {
                despacho.despacharTodo();
            } catch (Throwable e) {
                error[0] = e;
            }
        });
        automatico.start();
        try {
            assertTrue(fuente.entro.await(5, TimeUnit.SECONDS));
            despacho.despacharTodo(); // Debe ignorar otra salida automática mientras trabaja.
            assertThrows(IllegalStateException.class, () -> despacho.siguientePaso());
        } finally {
            fuente.continuar.countDown();
            automatico.join(5000);
        }
        assertFalse(automatico.isAlive());
        assertNull(error[0]);
        assertEquals(2, fuente.entregasConfirmadas);
        assertEquals(1, despacho.recorridos().length);
        assertTrue(despacho.recorridos()[0].isTerminado());
    }

    @Test
    void pasoYRecorridosDevueltosSonCopiasCompletas() {
        fuente.registrar("ALA-1", "Heredia");
        PasoRecorrido paso = despacho.siguientePaso();
        assertNotNull(paso);
        paso.getCamino()[0] = "Alterado";
        paso.getPedidosEntregados()[0] = "Otro ID";
        Recorrido[] copia = despacho.recorridos();
        copia[0].setTiempoTotal(999);
        copia[0].setTerminado(false);
        copia[0].getPasos()[0].getCamino()[0] = "Otro lugar";
        copia[0].getPasos()[0].getPedidosEntregados()[0] = "Otro pedido";
        copia[0].getPasos()[0] = null;
        Recorrido original = despacho.recorridos()[0];
        assertEquals(20, original.getTiempoTotal());
        assertTrue(original.isTerminado());
        assertArrayEquals(new String[]{"Alajuela", "Heredia"}, original.getPasos()[0].getCamino());
        assertArrayEquals(new String[]{"ALA-1"}, original.getPasos()[0].getPedidosEntregados());
    }

    @Test
    void unPedidoCanceladoEntrePasosNoSeEntrega() {
        fuente.registrar("ALA-1", "Heredia");
        Pedido orotina = fuente.registrar("ALA-2", "Orotina");
        assertNotNull(despacho.siguientePaso());
        orotina.cancelar("Cancelado antes del siguiente paso");
        assertNull(despacho.siguientePaso());
        assertEquals(EstadoPedido.CANCELADO, orotina.getEstado());
        assertEquals(0, fuente.ventaDe(orotina.getId()).getTiempoEntrega());
        assertEquals(2, fuente.historial.tamano());
        assertEquals(20, despacho.recorridos()[0].getTiempoTotal());
        assertTrue(despacho.recorridos()[0].isTerminado());
    }

    @Test
    void unPedidoRecuperadoEnRutaPuedeCompletarse() {
        Pedido pedido = fuente.registrar("ALA-1", "Heredia");
        pedido.setEstado(EstadoPedido.EN_RUTA);
        despacho.despacharTodo();
        comprobarEntrega(pedido, 20);
    }

    @Test
    void acumuladoFueraDeIntSeRechazaAntesDeConfirmarLaSiguienteEntrega() throws IOException {
        Path archivo = temporales.resolve("rutas.json");
        Files.writeString(archivo, """
                [
                  {"origen": "A", "destino": "B", "tiempo": 1500000000},
                  {"origen": "A", "destino": "C", "tiempo": 1600000000},
                  {"origen": "B", "destino": "C", "tiempo": 1500000000}
                ]
                """, StandardCharsets.UTF_8);
        DespachoService servicio = new DespachoService(new Sede("ALA", "Prueba", "A", 7002),
                new PlanificadorRutas(Grafo.cargar(archivo.toString())), fuente);
        Pedido b = fuente.registrar("ALA-1", "B");
        Pedido c = fuente.registrar("ALA-2", "C");
        assertNotNull(servicio.siguientePaso());
        comprobarEntrega(b, 1500000000);
        assertThrows(ArithmeticException.class, () -> servicio.siguientePaso());
        assertEquals(EstadoPedido.PENDIENTE, c.getEstado());
        assertEquals(0, fuente.ventaDe(c.getId()).getTiempoEntrega());
        assertEquals(1500000000, servicio.recorridos()[0].getTiempoTotal());
        assertEquals(1, fuente.entregasConfirmadas);
    }

    @Test
    void rechazaDependenciasNulasOSedeSinUbicacionValida() {
        PlanificadorRutas planificador = new PlanificadorRutas(
                Grafo.cargar(Path.of("config", "rutas.json").toString()));
        assertThrows(IllegalArgumentException.class, () -> new DespachoService(null, planificador, fuente));
        assertThrows(IllegalArgumentException.class, () -> new DespachoService(sede(), null, fuente));
        assertThrows(IllegalArgumentException.class, () -> new DespachoService(sede(), planificador, null));
        assertThrows(IllegalArgumentException.class,
                () -> new DespachoService(new Sede("", "Prueba", "Alajuela", 7002), planificador, fuente));
        assertThrows(IllegalArgumentException.class,
                () -> new DespachoService(new Sede("ALA", "Prueba", "No existe", 7002), planificador, fuente));
    }

    /**
     * Doble aislado, no es PedidoService ni sustituye sus pruebas de integración.
     * Simula ventas e inventario ya confirmados; las entregas solo actualizan registros existentes.
     * Su confirmación por grupo valida todo antes de cambiar estados: el adaptador real de P3
     * todavía debe implementar esa garantía también frente a fallos de persistencia.
     */
    private static class FuenteMemoria implements DespachoService.FuentePedidos {
        final Cola<Pedido> cola = new Cola<>();
        final ListaEnlazada<Pedido> historial = new ListaEnlazada<>();
        final ListaEnlazada<Venta> ventas = new ListaEnlazada<>();
        int existencia = 100;
        int descuentos;
        int gruposConfirmados;
        int entregasConfirmadas;
        boolean rechazar;
        boolean fallar;
        Runnable alConfirmar;
        CountDownLatch entro;
        CountDownLatch continuar;

        Pedido registrar(String id, String destino) {
            return registrar(id, destino, "ALA", false);
        }

        Pedido registrar(String id, String destino, String sede, boolean mostrador) {
            synchronized (cola) {
                Pedido pedido = new Pedido(id, sede, "2026-11-27T11:00:00", destino, mostrador,
                        new LineaPedido[]{new LineaPedido("P01", 1)});
                pedido.setEstado(EstadoPedido.PENDIENTE);
                historial.agregar(pedido);
                ventas.agregar(new Venta(pedido, "2026-11-27T11:00:00"));
                cola.encolar(pedido);
                existencia--;
                descuentos++;
                return pedido;
            }
        }

        Venta ventaDe(String id) {
            for (Venta venta : ventas.toArray(new Venta[0])) {
                if (id.equals(venta.getPedidoId())) {
                    return venta;
                }
            }
            return null;
        }

        @Override
        public Cola<Pedido> pendientes() {
            return cola;
        }

        @Override
        public boolean confirmarEntregas(String codigoSede, String[] ids, int acumulado) {
            if (entro != null) {
                entro.countDown();
                try {
                    if (!continuar.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("La prueba no liberó la confirmación");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Confirmación interrumpida", e);
                }
            }
            if (fallar) {
                throw new IllegalStateException("Fallo simulado antes de confirmar");
            }
            if (rechazar) {
                return false;
            }
            Pedido[] grupo = new Pedido[ids.length];
            Venta[] ventasGrupo = new Venta[ids.length];
            for (int i = 0; i < ids.length; i++) {
                for (Pedido pedido : historial.toArray(new Pedido[0])) {
                    if (ids[i].equals(pedido.getId()) && codigoSede.equals(pedido.getSede())
                            && !pedido.isMostrador() && (pedido.getEstado() == EstadoPedido.PENDIENTE
                            || pedido.getEstado() == EstadoPedido.EN_RUTA)) {
                        grupo[i] = pedido;
                    }
                }
                ventasGrupo[i] = ventaDe(ids[i]);
                if (grupo[i] == null || ventasGrupo[i] == null) {
                    return false;
                }
            }
            if (alConfirmar != null) {
                Runnable accion = alConfirmar;
                alConfirmar = null;
                accion.run();
            }
            for (int i = 0; i < grupo.length; i++) {
                grupo[i].setEstado(EstadoPedido.ENTREGADO);
                grupo[i].setTiempoTraslado(acumulado);
                ventasGrupo[i].setTiempoEntrega(acumulado);
            }
            gruposConfirmados++;
            entregasConfirmadas += ids.length;
            return true;
        }
    }
}

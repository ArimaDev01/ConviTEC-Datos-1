package convitec.servicios;

import convitec.estructuras.Cola;
import convitec.estructuras.ListaEnlazada;
import convitec.grafo.Grafo;
import convitec.grafo.PlanificadorRutas;
import convitec.modelo.EstadoPedido;
import convitec.modelo.LineaPedido;
import convitec.modelo.Pedido;
import convitec.modelo.Sede;
import convitec.modelo.Venta;
import convitec.persistencia.AlmacenJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;

class RelojVirtualTest {

    private Tiempo tiempo;
    private RelojVirtual reloj;
    private int despachos;

    @BeforeEach
    void crearRelojSinHilo() {
        tiempo = new Tiempo();
        reloj = new RelojVirtual(this::contarDespacho, tiempo, () -> { });
    }

    @AfterEach
    void detenerElHiloSiLaPruebaLoInicio() {
        reloj.detener();
    }

    private synchronized void contarDespacho() {
        despachos++;
    }

    private synchronized int cantidadDespachos() {
        return despachos;
    }

    private void comprobarEn(long segundos) {
        tiempo.segundos = segundos;
        reloj.comprobar();
    }

    private DespachoService crearDespacho(FuentePrueba fuente) {
        Grafo grafo = Grafo.cargar(Path.of("config", "rutas.json").toString());
        return new DespachoService(new Sede("ALA", "Alajuela", "Alajuela", 7002),
                new PlanificadorRutas(grafo), fuente);
    }

    @Test
    void calculaMinutoHoraYDiaEnLasNueveFronterasSolicitadas() {
        long[] segundos = {0, 659, 660, 661, 899, 900, 901, 1439, 1440};
        int[] minutos = {0, 659, 660, 661, 899, 900, 901, 1439, 0};
        String[] horas = {"00:00", "10:59", "11:00", "11:01", "14:59", "15:00", "15:01", "23:59", "00:00"};
        for (int i = 0; i < segundos.length; i++) {
            tiempo.segundos = segundos[i];
            assertEquals(minutos[i], reloj.minutoVirtual());
            assertEquals(horas[i], reloj.horaVirtual());
            assertEquals(i == 8 ? 1L : 0L, reloj.diaVirtual());
        }
    }

    @Test
    void soloLosMinutosOnceYQuinceGeneranDespachos() {
        long[] segundos = {0, 659, 660, 661, 899, 900, 901, 1439};
        int[] esperados = {0, 0, 1, 1, 1, 2, 2, 2};
        for (int i = 0; i < segundos.length; i++) {
            comprobarEn(segundos[i]);
            assertEquals(esperados[i], cantidadDespachos(), "Segundo epoch " + segundos[i]);
        }
    }

    @Test
    void repetirLaComprobacionEnElMismoMinutoNoRepiteElDespacho() {
        for (int i = 0; i < 20; i++) {
            comprobarEn(660);
        }
        assertEquals(1, cantidadDespachos());
        for (int i = 0; i < 20; i++) {
            comprobarEn(900);
        }
        assertEquals(2, cantidadDespachos());
    }

    @Test
    void alCambiarDeDiaSeHabilitanDeNuevoAmbosHorarios() {
        comprobarEn(660);
        comprobarEn(900);
        comprobarEn(1439);
        comprobarEn(1440);
        assertEquals(1, reloj.diaVirtual());
        assertEquals("00:00", reloj.horaVirtual());
        assertEquals(2, cantidadDespachos());
        comprobarEn(1440 + 660);
        comprobarEn(1440 + 660);
        comprobarEn(1440 + 900);
        assertEquals(4, cantidadDespachos());
    }

    private RelojVirtual relojPersistente(Path carpeta) {
        return new RelojVirtual(this::contarDespacho, tiempo, () -> { }, new AlmacenJson(carpeta.toString()));
    }

    @Test
    void reiniciarElProcesoConservaCadaSalidaYPermiteLasDelDiaSiguiente(@TempDir Path carpeta) {
        reloj = relojPersistente(carpeta);
        comprobarEn(660);
        reloj = relojPersistente(carpeta);
        comprobarEn(660);
        assertEquals(1, cantidadDespachos());
        comprobarEn(900);
        reloj = relojPersistente(carpeta);
        comprobarEn(900);
        comprobarEn(660);
        assertEquals(2, cantidadDespachos());
        comprobarEn(1440 + 660);
        assertEquals(3, cantidadDespachos());
    }

    @Test
    void unaSalidaQueFallaDespuesDeGuardarNoSeRepiteAlReiniciar(@TempDir Path carpeta) {
        AlmacenJson almacen = new AlmacenJson(carpeta.toString());
        reloj = new RelojVirtual(() -> {
            assertArrayEquals(new Long[]{660L}, almacen.cargarEstricto("salidas.json", Long[].class));
            throw new IllegalStateException("Entrega interrumpida");
        }, tiempo, () -> { }, almacen);
        assertThrows(IllegalStateException.class, () -> comprobarEn(660));
        reloj = relojPersistente(carpeta);
        comprobarEn(660);
        assertEquals(0, cantidadDespachos());
    }

    @Test
    void falloDeEscrituraImpideDespacharYConservaLaMarcaAnterior(@TempDir Path carpeta) {
        reloj = relojPersistente(carpeta);
        comprobarEn(660);
        AlmacenJson almacenFallido = new AlmacenJson(carpeta.toString()) {
            @Override
            public synchronized <T> void guardar(String archivo, T[] datos) {
                throw new UncheckedIOException("Escritura simulada", new IOException());
            }
        };
        reloj = new RelojVirtual(this::contarDespacho, tiempo, () -> { }, almacenFallido);
        assertThrows(UncheckedIOException.class, () -> comprobarEn(900));
        comprobarEn(900);
        assertEquals(1, cantidadDespachos());
        assertArrayEquals(new Long[]{660L}, almacenFallido.cargarEstricto("salidas.json", Long[].class));
        reloj = relojPersistente(carpeta);
        comprobarEn(901);
        assertEquals(1, cantidadDespachos());
    }

    @Test
    void unaMarcaPersistidaInvalidaImpideArrancarYSeConserva(@TempDir Path carpeta) throws IOException {
        Path archivo = carpeta.resolve("salidas.json");
        for (String invalido : new String[]{"[]", "[661]", "[660,900]", "[null]", "{"}) {
            Files.writeString(archivo, invalido);
            assertThrows(IllegalStateException.class, () -> relojPersistente(carpeta));
            assertEquals(invalido, Files.readString(archivo));
        }
    }

    @Test
    void lasMarcasSeConservanPorSede(@TempDir Path datos) {
        reloj = relojPersistente(datos.resolve("LIB"));
        comprobarEn(660);
        reloj = relojPersistente(datos.resolve("ALA"));
        comprobarEn(660);
        assertEquals(2, cantidadDespachos());
        reloj = relojPersistente(datos.resolve("LIB"));
        comprobarEn(660);
        assertEquals(2, cantidadDespachos());
    }

    @Test
    void iniciarLasComprobacionesDespuesDeUnaSalidaNoLaRecupera() {
        comprobarEn(661);
        assertEquals(0, cantidadDespachos());
        comprobarEn(900);
        assertEquals(1, cantidadDespachos());
    }

    @Test
    void perderLosMinutosExactosNoGeneraUnaRecuperacionTardia() {
        comprobarEn(659);
        comprobarEn(661);
        comprobarEn(899);
        comprobarEn(901);
        assertEquals(0, cantidadDespachos());
        comprobarEn(1440 + 660);
        assertEquals(1, cantidadDespachos());
    }

    @Test
    void saltarVariosDiasNoEjecutaLasSalidasHistoricas() {
        comprobarEn(659);
        comprobarEn(3L * 1440 + 901);
        assertEquals(3, reloj.diaVirtual());
        assertEquals(0, cantidadDespachos());
        comprobarEn(4L * 1440 + 660);
        assertEquals(1, cantidadDespachos());
    }

    @Test
    void retrocederDentroDelDiaNoRepiteUnaSalidaYaIntentada() {
        comprobarEn(660);
        comprobarEn(659);
        comprobarEn(660);
        assertEquals(1, cantidadDespachos());
        comprobarEn(900);
        assertEquals(2, cantidadDespachos());
    }

    @Test
    void retrocederAUnDiaAnteriorNoReabreSusHorarios() {
        comprobarEn(5L * 1440 + 660);
        comprobarEn(4L * 1440 + 660);
        comprobarEn(5L * 1440 + 660);
        assertEquals(1, cantidadDespachos());
        comprobarEn(5L * 1440 + 900);
        assertEquals(2, cantidadDespachos());
    }

    @Test
    void instantesAnterioresAlEpochConservanUnMinutoNoNegativo() {
        tiempo.segundos = -1;
        assertEquals(-1, reloj.diaVirtual());
        assertEquals(1439, reloj.minutoVirtual());
        assertEquals("23:59", reloj.horaVirtual());
    }

    @Test
    void comprobarManualmenteNoCreaUnHilo() {
        assertFalse(reloj.estaActivo());
        comprobarEn(660);
        assertEquals(1, cantidadDespachos());
        assertFalse(reloj.estaActivo());
    }

    @Test
    void excepcionDeDespachoSePropagaSinReintentarEseHorario() {
        boolean[] fallar = {true};
        reloj = new RelojVirtual(() -> {
            contarDespacho();
            if (fallar[0]) {
                throw new IllegalStateException("Fallo de despacho simulado");
            }
        }, tiempo, () -> { });
        assertThrows(IllegalStateException.class, () -> comprobarEn(660));
        comprobarEn(660);
        assertEquals(1, cantidadDespachos());
        fallar[0] = false;
        comprobarEn(900);
        assertEquals(2, cantidadDespachos());
    }

    @Test
    void unFalloDeLecturaNoMarcaLaSalidaNiDejaBloqueadaLaComprobacion() {
        int[] lecturas = {0};
        reloj = new RelojVirtual(this::contarDespacho, () -> {
            if (lecturas[0]++ == 0) {
                throw new IllegalStateException("Lectura de tiempo fallida");
            }
            return 660;
        }, () -> { });
        assertThrows(IllegalStateException.class, () -> reloj.comprobar());
        reloj.comprobar();
        assertEquals(1, cantidadDespachos());
    }

    @Test
    void comprobacionesConcurrentesNoSolapanDespachos() throws InterruptedException {
        CountDownLatch entro = new CountDownLatch(1);
        CountDownLatch continuar = new CountDownLatch(1);
        reloj = new RelojVirtual(() -> {
            contarDespacho();
            entro.countDown();
            esperar(continuar);
        }, tiempo, () -> { });
        tiempo.segundos = 660;
        Throwable[] error = new Throwable[1];
        Thread primera = new Thread(() -> {
            try {
                reloj.comprobar();
            } catch (Throwable e) {
                error[0] = e;
            }
        });
        primera.start();
        try {
            assertTrue(entro.await(5, TimeUnit.SECONDS));
            tiempo.segundos = 900;
            reloj.comprobar();
            assertEquals(1, cantidadDespachos());
        } finally {
            continuar.countDown();
            primera.join(5000);
        }
        assertFalse(primera.isAlive());
        assertNull(error[0]);
        reloj.comprobar();
        assertEquals(2, cantidadDespachos());
    }

    @Test
    void iniciarEsIdempotenteYDetenerInterrumpeLaEspera() throws InterruptedException {
        CountDownLatch enPausa = new CountDownLatch(1);
        CountDownLatch continuar = new CountDownLatch(1);
        boolean[] interrumpida = {false};
        reloj = new RelojVirtual(this::contarDespacho, tiempo, () -> {
            enPausa.countDown();
            try {
                continuar.await();
            } catch (InterruptedException e) {
                interrumpida[0] = true;
                throw e;
            }
        });
        try {
            reloj.iniciar();
            reloj.iniciar();
            assertTrue(enPausa.await(5, TimeUnit.SECONDS));
            assertTrue(reloj.estaActivo());
            reloj.detener();
            assertFalse(reloj.estaActivo());
            assertTrue(interrumpida[0]);
            reloj.detener();
        } finally {
            continuar.countDown();
            reloj.detener();
        }
    }

    @Test
    void reiniciarLaMismaInstanciaConservaLasMarcasDelHorario() throws InterruptedException {
        CountDownLatch[] pausas = {new CountDownLatch(1), new CountDownLatch(1)};
        CountDownLatch continuar = new CountDownLatch(1);
        int[] numeroPausa = {0};
        reloj = new RelojVirtual(this::contarDespacho, tiempo, () -> {
            pausas[numeroPausa[0]++].countDown();
            continuar.await();
        });
        tiempo.segundos = 660;
        try {
            reloj.iniciar();
            assertTrue(pausas[0].await(5, TimeUnit.SECONDS));
            reloj.detener();
            assertFalse(reloj.estaActivo());
            reloj.iniciar();
            assertTrue(pausas[1].await(5, TimeUnit.SECONDS));
            reloj.detener();
            assertFalse(reloj.estaActivo());
            assertEquals(1, cantidadDespachos());
            comprobarEn(1440 + 660);
            assertEquals(2, cantidadDespachos());
        } finally {
            continuar.countDown();
            reloj.detener();
        }
    }

    @Test
    void unaExcepcionDeDespachoNoMataElHiloPeriodico() throws InterruptedException {
        CountDownLatch enPausa = new CountDownLatch(1);
        CountDownLatch continuar = new CountDownLatch(1);
        int[] pausas = {0};
        reloj = new RelojVirtual(() -> {
            contarDespacho();
            if (tiempo.segundos == 660) {
                throw new IllegalStateException("Fallo esperado por la prueba del hilo");
            }
        }, tiempo, () -> {
            if (pausas[0]++ == 0) {
                tiempo.segundos = 900; // Avance simulado, sin esperar segundos reales.
            } else {
                enPausa.countDown();
                continuar.await();
            }
        });
        tiempo.segundos = 660;
        try {
            reloj.iniciar();
            assertTrue(enPausa.await(5, TimeUnit.SECONDS));
            assertTrue(reloj.estaActivo());
            assertEquals(2, cantidadDespachos());
        } finally {
            reloj.detener();
            continuar.countDown();
        }
        assertFalse(reloj.estaActivo());
    }

    @Test
    void detenerDesdeElPropioHiloNoSeEsperaASiMismo() throws InterruptedException {
        CountDownLatch detenidoDesdeDentro = new CountDownLatch(1);
        reloj = new RelojVirtual(() -> {
            reloj.detener();
            detenidoDesdeDentro.countDown();
        }, tiempo, () -> fail("No debe entrar en pausa después de solicitar su propia interrupción"));
        tiempo.segundos = 660;
        reloj.iniciar();
        assertTrue(detenidoDesdeDentro.await(5, TimeUnit.SECONDS));
        reloj.detener();
        assertFalse(reloj.estaActivo());
    }

    @Test
    void detenerSeRespetaAunqueElDespachoConsumaLaInterrupcion() throws InterruptedException {
        CountDownLatch enDespacho = new CountDownLatch(1);
        CountDownLatch continuar = new CountDownLatch(1);
        boolean[] consumida = {false};
        int[] pausas = {0};
        reloj = new RelojVirtual(() -> {
            enDespacho.countDown();
            try {
                continuar.await();
            } catch (InterruptedException e) {
                consumida[0] = true; // Simula una dependencia que retorna con la marca limpia.
            }
        }, () -> 660, () -> {
            pausas[0]++;
            throw new InterruptedException();
        });
        try {
            reloj.iniciar();
            assertTrue(enDespacho.await(5, TimeUnit.SECONDS));
            reloj.detener();
            assertFalse(reloj.estaActivo());
            assertTrue(consumida[0]);
            assertEquals(0, pausas[0]);
        } finally {
            continuar.countDown();
            reloj.detener();
        }
    }

    @Test
    void constructorPublicoConClockFijoDespachaSinEsperarTiempoReal() {
        FuentePrueba fuente = new FuentePrueba();
        Pedido pedido = fuente.registrar("ALA-1", "Heredia");
        DespachoService despacho = crearDespacho(fuente);
        reloj = new RelojVirtual(despacho, Clock.fixed(Instant.ofEpochSecond(660), ZoneOffset.UTC));
        assertEquals("11:00", reloj.horaVirtual());
        reloj.comprobar();
        reloj.comprobar();
        assertEquals(EstadoPedido.ENTREGADO, pedido.getEstado());
        assertEquals(20, fuente.ventas.obtener(0).getTiempoEntrega());
        assertEquals(1, fuente.confirmaciones);
        assertEquals(1, despacho.recorridos().length);
    }

    @Test
    void unRecorridoManualActivoHaceQueLaSalidaSeOmitaSinReintento() {
        FuentePrueba fuente = new FuentePrueba();
        fuente.registrar("ALA-1", "Heredia");
        Pedido orotina = fuente.registrar("ALA-2", "Orotina");
        DespachoService despacho = crearDespacho(fuente);
        reloj = new RelojVirtual(despacho::despacharTodo, tiempo, () -> { });
        assertNotNull(despacho.siguientePaso());
        comprobarEn(660);
        assertEquals(EstadoPedido.PENDIENTE, orotina.getEstado());
        assertEquals(1, despacho.recorridos().length);
        assertNotNull(despacho.siguientePaso());
        Pedido nuevo = fuente.registrar("ALA-3", "Cartago");
        comprobarEn(660);
        comprobarEn(661);
        assertEquals(EstadoPedido.PENDIENTE, nuevo.getEstado());
        comprobarEn(900);
        assertEquals(EstadoPedido.ENTREGADO, nuevo.getEstado());
        assertEquals(2, despacho.recorridos().length);
        assertEquals(95, despacho.recorridos()[0].getTiempoTotal());
        assertEquals(80, despacho.recorridos()[1].getTiempoTotal());
    }

    @Test
    void unaOperacionManualSimultaneaNoSeSolapaConLaSalidaDelReloj() throws InterruptedException {
        FuentePrueba fuente = new FuentePrueba();
        Pedido pedido = fuente.registrar("ALA-1", "Heredia");
        fuente.entro = new CountDownLatch(1);
        fuente.continuar = new CountDownLatch(1);
        DespachoService despacho = crearDespacho(fuente);
        reloj = new RelojVirtual(despacho::despacharTodo, tiempo, () -> { });
        Throwable[] error = new Throwable[1];
        Thread manual = new Thread(() -> {
            try {
                despacho.siguientePaso();
            } catch (Throwable e) {
                error[0] = e;
            }
        });
        manual.start();
        try {
            assertTrue(fuente.entro.await(5, TimeUnit.SECONDS));
            comprobarEn(660);
        } finally {
            fuente.continuar.countDown();
            manual.join(5000);
        }
        assertFalse(manual.isAlive());
        assertNull(error[0]);
        assertEquals(EstadoPedido.ENTREGADO, pedido.getEstado());
        assertEquals(1, fuente.confirmaciones);
        Pedido nuevo = fuente.registrar("ALA-2", "Orotina");
        comprobarEn(660);
        assertEquals(EstadoPedido.PENDIENTE, nuevo.getEstado());
        assertEquals(1, despacho.recorridos().length);
    }

    @Test
    void unaSalidaSinPedidosNoSeRepiteSiLleganPedidosDuranteEseMinuto() {
        FuentePrueba fuente = new FuentePrueba();
        DespachoService despacho = crearDespacho(fuente);
        reloj = new RelojVirtual(despacho::despacharTodo, tiempo, () -> { });
        comprobarEn(660);
        Pedido nuevo = fuente.registrar("ALA-1", "Heredia");
        comprobarEn(660);
        assertEquals(EstadoPedido.PENDIENTE, nuevo.getEstado());
        assertEquals(0, despacho.recorridos().length);
        comprobarEn(900);
        assertEquals(EstadoPedido.ENTREGADO, nuevo.getEstado());
    }

    @Test
    void rechazaDependenciasNulas() {
        assertThrows(IllegalArgumentException.class, () -> new RelojVirtual((DespachoService) null));
        DespachoService despacho = crearDespacho(new FuentePrueba());
        assertThrows(IllegalArgumentException.class, () -> new RelojVirtual(despacho, null));
        assertThrows(IllegalArgumentException.class, () -> new RelojVirtual(null, tiempo, () -> { }));
        assertThrows(IllegalArgumentException.class, () -> new RelojVirtual(this::contarDespacho, null, () -> { }));
        assertThrows(IllegalArgumentException.class, () -> new RelojVirtual(this::contarDespacho, tiempo, null));
    }

    private static void esperar(CountDownLatch senal) {
        try {
            if (!senal.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("La prueba no liberó la señal");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Espera de prueba interrumpida", e);
        }
    }

    private static class Tiempo implements LongSupplier {
        volatile long segundos;

        @Override
        public long getAsLong() {
            return segundos;
        }
    }

    /** Doble de P3 aislado en pruebas; el DespachoService utilizado sí es el real de P2. */
    private static class FuentePrueba implements DespachoService.FuentePedidos {
        final Cola<Pedido> cola = new Cola<>();
        final ListaEnlazada<Pedido> pedidos = new ListaEnlazada<>();
        final ListaEnlazada<Venta> ventas = new ListaEnlazada<>();
        int confirmaciones;
        CountDownLatch entro;
        CountDownLatch continuar;

        Pedido registrar(String id, String destino) {
            synchronized (cola) {
                Pedido pedido = new Pedido(id, "ALA", "2026-11-27T11:00:00", destino, false, new LineaPedido[0]);
                pedido.setEstado(EstadoPedido.PENDIENTE);
                pedidos.agregar(pedido);
                ventas.agregar(new Venta(pedido, "2026-11-27T11:00:00"));
                cola.encolar(pedido);
                return pedido;
            }
        }

        @Override
        public Cola<Pedido> pendientes() {
            return cola;
        }

        @Override
        public boolean confirmarEntregas(String codigoSede, String[] ids, int acumulado) {
            if (entro != null) {
                entro.countDown();
                esperar(continuar);
            }
            Pedido[] grupo = new Pedido[ids.length];
            Venta[] ventasGrupo = new Venta[ids.length];
            for (int i = 0; i < ids.length; i++) {
                for (Pedido pedido : pedidos.toArray(new Pedido[0])) {
                    if (ids[i].equals(pedido.getId()) && codigoSede.equals(pedido.getSede())
                            && pedido.getEstado() == EstadoPedido.PENDIENTE) {
                        grupo[i] = pedido;
                    }
                }
                for (Venta venta : ventas.toArray(new Venta[0])) {
                    if (ids[i].equals(venta.getPedidoId())) {
                        ventasGrupo[i] = venta;
                    }
                }
                if (grupo[i] == null || ventasGrupo[i] == null) {
                    return false;
                }
            }
            for (int i = 0; i < ids.length; i++) {
                grupo[i].setEstado(EstadoPedido.ENTREGADO);
                grupo[i].setTiempoTraslado(acumulado);
                ventasGrupo[i].setTiempoEntrega(acumulado);
            }
            confirmaciones++;
            return true;
        }
    }
}

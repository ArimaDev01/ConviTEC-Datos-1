package convitec.servicios;

import com.google.gson.Gson;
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
import convitec.persistencia.AlmacenJson;
import convitec.persistencia.Config;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DespachoPersistenciaTest {

    @TempDir
    Path temporal;

    private Path carpeta;
    private FuentePersistida fuente;
    private PlanificadorRutas planificador;
    private DespachoService despacho;

    @BeforeEach
    void prepararSedeTemporal() {
        carpeta = temporal.resolve("ALA");
        fuente = new FuentePersistida(carpeta, "ALA");
        planificador = new PlanificadorRutas(Grafo.cargar(Path.of("config", "rutas.json").toString()));
        despacho = crear(fuente);
    }

    private Sede sede() {
        return new Sede("ALA", "Alajuela", "Alajuela", 7002);
    }

    private DespachoService crear(FuentePersistida origen) {
        return new DespachoService(sede(), planificador, origen, carpeta.toString());
    }

    private Path archivo() {
        return carpeta.resolve("recorridos.json");
    }

    private void guardarFixture(Recorrido[] recorridos) {
        new AlmacenJson(carpeta.toString()).guardar("recorridos.json", recorridos);
    }

    private void comparar(Recorrido esperado, Recorrido obtenido) {
        assertEquals(esperado.getSede(), obtenido.getSede());
        assertEquals(esperado.getHoraSalida(), obtenido.getHoraSalida());
        assertEquals(esperado.getTiempoTotal(), obtenido.getTiempoTotal());
        assertEquals(esperado.isTerminado(), obtenido.isTerminado());
        assertEquals(esperado.getPasos().length, obtenido.getPasos().length);
        for (int i = 0; i < esperado.getPasos().length; i++) {
            PasoRecorrido a = esperado.getPasos()[i];
            PasoRecorrido b = obtenido.getPasos()[i];
            assertEquals(a.getDesde(), b.getDesde());
            assertEquals(a.getHasta(), b.getHasta());
            assertEquals(a.getMinutos(), b.getMinutos());
            assertEquals(a.getTiempoAcumulado(), b.getTiempoAcumulado());
            assertArrayEquals(a.getCamino(), b.getCamino());
            assertArrayEquals(a.getPedidosEntregados(), b.getPedidosEntregados());
        }
    }

    @Test
    void guardaUnRecorridoYRecuperaTodosSusDatosAlReiniciar() {
        fuente.registrar("ALA-1", "Paraíso");
        despacho.despacharTodo();
        Recorrido esperado = despacho.recorridos()[0];
        FuentePersistida reiniciada = new FuentePersistida(carpeta, "ALA");
        DespachoService recuperado = crear(reiniciada);
        assertEquals(1, recuperado.recorridos().length);
        comparar(esperado, recuperado.recorridos()[0]);
        assertEquals(95, recuperado.recorridos()[0].getTiempoTotal());
        assertNull(recuperado.getMotivoBloqueo());
    }

    @Test
    void guardaVariosRecorridosSinPerderLosAnteriores() {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        Recorrido primero = despacho.recorridos()[0];
        fuente.registrar("ALA-2", "Cartago");
        despacho.despacharTodo();
        DespachoService recuperado = crear(new FuentePersistida(carpeta, "ALA"));
        assertEquals(2, recuperado.recorridos().length);
        comparar(primero, recuperado.recorridos()[0]);
        assertEquals(80, recuperado.recorridos()[1].getTiempoTotal());
    }

    @Test
    void conservaLosDestinosCaminosTramosYAcumuladosDeVariosPasos() {
        fuente.registrar("ALA-1", "Turrialba");
        fuente.registrar("ALA-2", "Orotina");
        fuente.registrar("ALA-3", "Heredia");
        despacho.despacharTodo();
        DespachoService recuperado = crear(new FuentePersistida(carpeta, "ALA"));
        Recorrido recorrido = recuperado.recorridos()[0];
        comparar(despacho.recorridos()[0], recorrido);
        assertEquals(3, recorrido.getPasos().length);
        assertEquals("Heredia", recorrido.getPasos()[0].getHasta());
        assertEquals("Orotina", recorrido.getPasos()[1].getHasta());
        assertEquals("Turrialba", recorrido.getPasos()[2].getHasta());
        assertEquals(75, recorrido.getPasos()[1].getMinutos());
        assertEquals(95, recorrido.getPasos()[1].getTiempoAcumulado());
        assertEquals(195, recorrido.getPasos()[2].getMinutos());
        assertEquals(290, recorrido.getTiempoTotal());
    }

    @Test
    void primerArranqueSinArchivoTieneHistorialVacioYNoCreaElArchivo() {
        assertFalse(Files.exists(archivo()));
        assertEquals(0, despacho.recorridos().length);
        assertNull(despacho.getMotivoBloqueo());
        despacho.despacharTodo();
        assertFalse(Files.exists(archivo()));
    }

    @Test
    void puedeGuardarYRecuperarUnHistorialVacio() {
        despacho.guardarRecorridos();
        assertTrue(Files.exists(archivo()));
        DespachoService recuperado = crear(new FuentePersistida(carpeta, "ALA"));
        assertEquals(0, recuperado.recorridos().length);
        assertNull(recuperado.getMotivoBloqueo());
    }

    @Test
    void unArregloVacioConEspaciosEsUnHistorialValido() throws IOException {
        Files.writeString(archivo(), " [ \n\t ] ", StandardCharsets.UTF_8);
        assertEquals(0, crear(fuente).recorridos().length);
    }

    @Test
    void archivoDanadoSeConservaYNoSeAceptaComoUnHistorialVacio() throws IOException {
        String danado = "{ contenido roto [[";
        Files.writeString(archivo(), danado, StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> crear(fuente));
        assertEquals(danado, Files.readString(archivo(), StandardCharsets.UTF_8));
    }

    @Test
    void respaldoDanadoPendienteDeRevisionBloqueaUnFalsoPrimerArranque() throws IOException {
        Path respaldo = carpeta.resolve("recorridos.json.danado");
        Files.writeString(respaldo, "historial por rescatar");
        assertThrows(IllegalStateException.class, () -> crear(fuente));
        assertFalse(Files.exists(archivo()));
        assertEquals("historial por rescatar", Files.readString(respaldo));
    }

    @Test
    void archivoExistenteVacioNoSeSobrescribeSilenciosamente() throws IOException {
        Files.writeString(archivo(), "", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> crear(fuente));
        assertEquals(0, Files.size(archivo()));
    }

    @Test
    void jsonNullNoSeConfundeConUnArregloVacio() throws IOException {
        Files.writeString(archivo(), "null", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> crear(fuente));
        assertEquals("null", Files.readString(archivo(), StandardCharsets.UTF_8));
    }

    @Test
    void datosNoUtf8SeConservanYProvocanUnErrorVisible() throws IOException {
        byte[] danados = {(byte) 0xC3, (byte) 0x28};
        Files.write(archivo(), danados);
        assertThrows(UncheckedIOException.class, () -> crear(fuente));
        assertArrayEquals(danados, Files.readAllBytes(archivo()));
    }

    @Test
    void unaEntradaNulaSeRechazaSinDestruirElArchivo() throws IOException {
        Files.writeString(archivo(), "[null]", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> crear(fuente));
        assertEquals("[null]", Files.readString(archivo(), StandardCharsets.UTF_8));
    }

    @Test
    void guardarYRecargarRepetidamenteNoDuplicaLosRecorridos() {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        for (int i = 0; i < 3; i++) {
            DespachoService recuperado = crear(new FuentePersistida(carpeta, "ALA"));
            recuperado.guardarRecorridos();
            assertEquals(1, recuperado.recorridos().length);
        }
        assertEquals(1, new AlmacenJson(carpeta.toString()).cargar("recorridos.json", Recorrido[].class).length);
    }

    @Test
    void puedeAgregarOtroRecorridoDespuesDeRecuperarElHistorial() {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        Recorrido primero = despacho.recorridos()[0];
        FuentePersistida reiniciada = new FuentePersistida(carpeta, "ALA");
        DespachoService recuperado = crear(reiniciada);
        reiniciada.registrar("ALA-2", "Cartago");
        recuperado.despacharTodo();
        DespachoService segundaRecarga = crear(new FuentePersistida(carpeta, "ALA"));
        assertEquals(2, segundaRecarga.recorridos().length);
        comparar(primero, segundaRecarga.recorridos()[0]);
        assertEquals("Alajuela", segundaRecarga.recorridos()[1].getPasos()[0].getDesde());
    }

    @Test
    void pedidosPersistidosComoEntregadosNoSeEntreganDeNuevo() {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        FuentePersistida reiniciada = new FuentePersistida(carpeta, "ALA");
        DespachoService recuperado = crear(reiniciada);
        recuperado.despacharTodo();
        assertNull(recuperado.siguientePaso());
        assertEquals(0, reiniciada.confirmaciones);
        assertEquals(1, recuperado.recorridos().length);
        assertEquals(1, reiniciada.pedidos.tamano());
        assertEquals(EstadoPedido.ENTREGADO, reiniciada.pedidos.obtener(0).getEstado());
        assertEquals(20, reiniciada.ventas.obtener(0).getTiempoEntrega());
    }

    @Test
    void datosDeAlajuelaYDeLimonPermanecenSeparados() throws IOException {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        byte[] alajuela = Files.readAllBytes(archivo());
        Path carpetaLimon = temporal.resolve("LIM");
        FuentePersistida limon = new FuentePersistida(carpetaLimon, "LIM");
        limon.registrar("LIM-1", "Guápiles");
        DespachoService despachoLimon = new DespachoService(new Sede("LIM", "Limón", "Limón", 7004),
                planificador, limon, carpetaLimon.toString());
        despachoLimon.despacharTodo();
        assertArrayEquals(alajuela, Files.readAllBytes(archivo()));
        assertEquals("ALA", crear(new FuentePersistida(carpeta, "ALA")).recorridos()[0].getSede());
        DespachoService recuperadoLimon = new DespachoService(new Sede("LIM", "Limón", "Limón", 7004),
                planificador, new FuentePersistida(carpetaLimon, "LIM"), carpetaLimon.toString());
        assertEquals("LIM", recuperadoLimon.recorridos()[0].getSede());
        assertEquals(120, recuperadoLimon.recorridos()[0].getTiempoTotal());
    }

    @Test
    void rechazaUnaCarpetaCuyoCodigoNoCorrespondeALaSede() {
        Path otra = temporal.resolve("LIM");
        assertThrows(IllegalArgumentException.class,
                () -> new DespachoService(sede(), planificador, fuente, otra.toString()));
        assertFalse(Files.exists(otra));
        assertThrows(IllegalArgumentException.class,
                () -> new DespachoService(sede(), planificador, fuente, (String) null));
    }

    @Test
    void fabricaUtilizaLaCarpetaDeLaSedeDefinidaEnConfig() throws IOException {
        Path configuracion = Files.createDirectory(temporal.resolve("config"));
        Path datos = temporal.resolve("datos");
        Sede[] sedes = {new Sede("LIB", "Liberia", "Liberia", 7001), sede(),
                new Sede("SJO", "San José", "San José", 7003), new Sede("LIM", "Limón", "Limón", 7004)};
        Gson gson = new Gson();
        Files.writeString(configuracion.resolve("sedes.json"), gson.toJson(sedes), StandardCharsets.UTF_8);
        Files.writeString(configuracion.resolve("productos.json"), "[]", StandardCharsets.UTF_8);
        Files.writeString(configuracion.resolve("app.json"),
                "{\"carpetaDatos\":" + gson.toJson(datos.toString()) + "}", StandardCharsets.UTF_8);
        Config config = Config.cargar(configuracion.toString(), "ALA");
        FuentePersistida origen = new FuentePersistida(Path.of(config.getCarpetaDatosSede()), "ALA");
        origen.registrar("ALA-1", "Heredia");
        DespachoService creado = DespachoService.crear(config, planificador, origen);
        creado.despacharTodo();
        assertTrue(Files.exists(datos.resolve("ALA").resolve("recorridos.json")));
        assertEquals(20, creado.recorridos()[0].getTiempoTotal());
    }

    @Test
    void unRecorridoDeOtraSedeDentroDelArchivoSeRechaza() throws IOException {
        guardarFixture(new Recorrido[]{new Recorrido("LIM", "2026-11-27T11:00:00")});
        String original = Files.readString(archivo());
        assertThrows(IllegalStateException.class, () -> crear(fuente));
        assertEquals(original, Files.readString(archivo()));
    }

    @Test
    void rechazaEntregasDuplicadasEnUnHistorialSinReescribirlo() throws IOException {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        Recorrido recorrido = despacho.recorridos()[0];
        guardarFixture(new Recorrido[]{recorrido, recorrido});
        String original = Files.readString(archivo());
        assertThrows(IllegalStateException.class, () -> crear(fuente));
        assertEquals(original, Files.readString(archivo()));
    }

    @Test
    void rechazaTiemposIncoherentesSinReescribirElHistorial() throws IOException {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        Recorrido recorrido = despacho.recorridos()[0];
        recorrido.setTiempoTotal(999);
        guardarFixture(new Recorrido[]{recorrido});
        String original = Files.readString(archivo());
        assertThrows(IllegalStateException.class, () -> crear(fuente));
        assertEquals(original, Files.readString(archivo()));
    }

    @Test
    void elHistorialNoDependeDeQueElGrafoActualConserveLasRutasAntiguas() throws IOException {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        Path rutas = temporal.resolve("nuevas-rutas.json");
        Files.writeString(rutas, """
                [{"origen":"Alajuela","destino":"Orotina","tiempo":7}]
                """, StandardCharsets.UTF_8);
        PlanificadorRutas nuevo = new PlanificadorRutas(Grafo.cargar(rutas.toString()));
        DespachoService recuperado = new DespachoService(sede(), nuevo,
                new FuentePersistida(carpeta, "ALA"), carpeta.toString());
        assertNull(recuperado.getMotivoBloqueo());
        assertEquals("Heredia", recuperado.recorridos()[0].getPasos()[0].getHasta());
        assertEquals(20, recuperado.recorridos()[0].getTiempoTotal());
    }

    @Test
    void guardaLaMarcaDeInicioAntesDeConfirmarConP3() {
        fuente.registrar("ALA-1", "Heredia");
        boolean[] observado = {false};
        fuente.antesDeConfirmar = () -> {
            Recorrido[] datos = new AlmacenJson(carpeta.toString()).cargar("recorridos.json", Recorrido[].class);
            assertEquals(1, datos.length);
            assertFalse(datos[0].isTerminado());
            assertEquals(0, datos[0].getPasos().length);
            assertEquals(EstadoPedido.PENDIENTE, fuente.pedidos.obtener(0).getEstado());
            observado[0] = true;
        };
        despacho.despacharTodo();
        assertTrue(observado[0]);
        assertTrue(crear(new FuentePersistida(carpeta, "ALA")).recorridos()[0].isTerminado());
    }

    @Test
    void reinicioConRecorridoInterrumpidoConservaElHistorialYBloqueaDespachos() throws IOException {
        fuente.registrar("ALA-1", "Heredia");
        fuente.registrar("ALA-2", "Orotina");
        assertNotNull(despacho.siguientePaso());
        String original = Files.readString(archivo());
        FuentePersistida reiniciada = new FuentePersistida(carpeta, "ALA");
        DespachoService recuperado = crear(reiniciada);
        assertNotNull(recuperado.getMotivoBloqueo());
        assertTrue(recuperado.getMotivoBloqueo().contains("interrumpido"));
        assertEquals(1, recuperado.recorridos().length);
        assertFalse(recuperado.recorridos()[0].isTerminado());
        assertEquals(20, recuperado.recorridos()[0].getTiempoTotal());
        assertThrows(IllegalStateException.class, () -> recuperado.siguientePaso());
        assertThrows(IllegalStateException.class, () -> recuperado.despacharTodo());
        assertThrows(IllegalStateException.class, () -> recuperado.guardarRecorridos());
        assertEquals(0, reiniciada.confirmaciones);
        assertEquals(original, Files.readString(archivo()));
    }

    @Test
    void unaMarcaInicialSinPasosTambienRequiereConciliacionAlReiniciar() {
        fuente.registrar("ALA-1", "Heredia");
        fuente.rechazar = true;
        assertThrows(IllegalStateException.class, () -> despacho.siguientePaso());
        DespachoService recuperado = crear(new FuentePersistida(carpeta, "ALA"));
        assertNotNull(recuperado.getMotivoBloqueo());
        assertEquals(0, recuperado.recorridos()[0].getPasos().length);
        assertFalse(recuperado.recorridos()[0].isTerminado());
        assertThrows(IllegalStateException.class, () -> recuperado.despacharTodo());
    }

    @Test
    void unPedidoEntregadoEnRecorridosPeroPendienteEnP3BloqueaUnaReentrega() throws IOException {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        AlmacenJson almacen = new AlmacenJson(carpeta.toString());
        Pedido[] pedidos = almacen.cargar("pedidos.json", Pedido[].class);
        pedidos[0].setEstado(EstadoPedido.PENDIENTE);
        almacen.guardar("pedidos.json", pedidos);
        String original = Files.readString(archivo());
        FuentePersistida reiniciada = new FuentePersistida(carpeta, "ALA");
        DespachoService recuperado = crear(reiniciada);
        assertTrue(recuperado.getMotivoBloqueo().contains("ALA-1"));
        assertThrows(IllegalStateException.class, () -> recuperado.despacharTodo());
        assertEquals(0, reiniciada.confirmaciones);
        assertEquals(EstadoPedido.PENDIENTE, reiniciada.pedidos.obtener(0).getEstado());
        assertEquals(original, Files.readString(archivo()));
    }

    @Test
    void tambienDetectaUnaReinsercionContradictoriaDuranteLaEjecucion() {
        Pedido pedido = fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        pedido.setEstado(EstadoPedido.PENDIENTE);
        fuente.cola.encolar(pedido);
        assertThrows(IllegalStateException.class, () -> despacho.siguientePaso());
        assertEquals(1, fuente.confirmaciones);
        assertEquals(1, despacho.recorridos().length);
        assertNotNull(despacho.getMotivoBloqueo());
    }

    @Test
    void falloDeLaMarcaInicialImpideConfirmarPedidos() {
        fuente.registrar("ALA-1", "Heredia");
        AlmacenConFallo almacen = new AlmacenConFallo(carpeta);
        almacen.fallarSiempre = true;
        DespachoService servicio = new DespachoService(sede(), planificador, fuente, carpeta.toString(), almacen);
        assertThrows(UncheckedIOException.class, () -> servicio.siguientePaso());
        assertEquals(0, fuente.confirmaciones);
        assertEquals(EstadoPedido.PENDIENTE, fuente.pedidos.obtener(0).getEstado());
        assertFalse(Files.exists(archivo()));
        almacen.fallarSiempre = false;
        servicio.guardarRecorridos();
        assertNotNull(servicio.siguientePaso());
        assertEquals(1, fuente.confirmaciones);
        assertTrue(servicio.recorridos()[0].isTerminado());
    }

    @Test
    void falloDespuesDeConfirmarConservaLaEntregaEnMemoriaYPermiteGuardarSinRepetirla() {
        fuente.registrar("ALA-1", "Heredia");
        AlmacenConFallo almacen = new AlmacenConFallo(carpeta);
        almacen.fallarEn = 2; // Inicio durable correcto; falla el guardado posterior a la entrega.
        DespachoService servicio = new DespachoService(sede(), planificador, fuente, carpeta.toString(), almacen);
        assertThrows(UncheckedIOException.class, () -> servicio.siguientePaso());
        assertEquals(1, fuente.confirmaciones);
        assertEquals(EstadoPedido.ENTREGADO, fuente.pedidos.obtener(0).getEstado());
        assertEquals(20, servicio.recorridos()[0].getTiempoTotal());
        assertNotNull(servicio.getMotivoBloqueo());
        almacen.fallarSiempre = true;
        fuente.registrar("ALA-2", "Cartago");
        assertThrows(UncheckedIOException.class, () -> servicio.despacharTodo());
        assertEquals(1, fuente.confirmaciones);
        almacen.fallarSiempre = false;
        servicio.guardarRecorridos();
        assertNull(servicio.getMotivoBloqueo());
        assertEquals(1, fuente.confirmaciones);
        FuentePersistida reiniciada = new FuentePersistida(carpeta, "ALA");
        DespachoService recuperado = crear(reiniciada);
        recuperado.despacharTodo();
        assertEquals(1, reiniciada.confirmaciones); // Solo el pedido nuevo a Cartago.
        assertEquals(2, recuperado.recorridos().length);
        assertEquals(20, recuperado.recorridos()[0].getTiempoTotal());
        assertEquals(80, recuperado.recorridos()[1].getTiempoTotal());
    }

    @Test
    void unCorteEntreLaConfirmacionYElGuardadoQuedaMarcadoComoIncierto() {
        fuente.registrar("ALA-1", "Heredia");
        AlmacenConFallo almacen = new AlmacenConFallo(carpeta);
        almacen.fallarEn = 2;
        DespachoService servicio = new DespachoService(sede(), planificador, fuente, carpeta.toString(), almacen);
        assertThrows(UncheckedIOException.class, () -> servicio.siguientePaso());
        FuentePersistida reiniciada = new FuentePersistida(carpeta, "ALA");
        DespachoService recuperado = crear(reiniciada);
        assertEquals(EstadoPedido.ENTREGADO, reiniciada.pedidos.obtener(0).getEstado());
        assertTrue(reiniciada.cola.estaVacia());
        assertNotNull(recuperado.getMotivoBloqueo());
        assertFalse(recuperado.recorridos()[0].isTerminado());
        assertEquals(0, recuperado.recorridos()[0].getPasos().length);
        assertThrows(IllegalStateException.class, () -> recuperado.despacharTodo());
        assertEquals(0, reiniciada.confirmaciones);
    }

    @Test
    void lasCopiasDelHistorialRecuperadoNoAlteranLoQueSeGuarda() {
        fuente.registrar("ALA-1", "Heredia");
        despacho.despacharTodo();
        DespachoService recuperado = crear(new FuentePersistida(carpeta, "ALA"));
        Recorrido[] copia = recuperado.recorridos();
        copia[0].setTiempoTotal(999);
        copia[0].getPasos()[0].getCamino()[0] = "Alterado";
        recuperado.guardarRecorridos();
        DespachoService otraRecarga = crear(new FuentePersistida(carpeta, "ALA"));
        assertEquals(20, otraRecarga.recorridos()[0].getTiempoTotal());
        assertEquals("Alajuela", otraRecarga.recorridos()[0].getPasos()[0].getCamino()[0]);
    }

    /** Falla antes de delegar: prueba errores de P2, sin alterar el código de persistencia de P1. */
    private static class AlmacenConFallo extends AlmacenJson {
        int escrituras;
        int fallarEn;
        boolean fallarSiempre;

        AlmacenConFallo(Path carpeta) {
            super(carpeta.toString());
        }

        @Override
        public <T> void guardar(String archivo, T[] datos) {
            escrituras++;
            if (fallarSiempre || escrituras == fallarEn) {
                throw new UncheckedIOException("Fallo de escritura simulado", new IOException("Prueba"));
            }
            super.guardar(archivo, datos);
        }
    }

    /**
     * Doble de P3 con archivos temporales para probar reinicios. No constituye su adaptador real
     * ni demuestra atomicidad entre pedidos.json y ventas.json; estas pruebas no inyectan fallos
     * entre las escrituras de P3, cuya garantía sigue pendiente de implementar por su responsable.
     */
    private static class FuentePersistida implements DespachoService.FuentePedidos {
        final Cola<Pedido> cola = new Cola<>();
        final ListaEnlazada<Pedido> pedidos = new ListaEnlazada<>();
        final ListaEnlazada<Venta> ventas = new ListaEnlazada<>();
        final AlmacenJson almacen;
        final String codigo;
        int confirmaciones;
        boolean rechazar;
        Runnable antesDeConfirmar;

        FuentePersistida(Path carpeta, String codigo) {
            this.codigo = codigo;
            almacen = new AlmacenJson(carpeta.toString());
            for (Pedido pedido : almacen.cargar("pedidos.json", Pedido[].class)) {
                pedidos.agregar(pedido);
                if (pedido.getEstado() == EstadoPedido.PENDIENTE || pedido.getEstado() == EstadoPedido.EN_RUTA) {
                    cola.encolar(pedido);
                }
            }
            for (Venta venta : almacen.cargar("ventas.json", Venta[].class)) {
                ventas.agregar(venta);
            }
        }

        Pedido registrar(String id, String destino) {
            Pedido pedido = new Pedido(id, codigo, "2026-11-27T11:00:00", destino, false, new LineaPedido[0]);
            pedido.setEstado(EstadoPedido.PENDIENTE);
            pedidos.agregar(pedido);
            ventas.agregar(new Venta(pedido, "2026-11-27T11:00:00"));
            cola.encolar(pedido);
            guardar();
            return pedido;
        }

        void guardar() {
            almacen.guardar("pedidos.json", pedidos.toArray(new Pedido[0]));
            almacen.guardar("ventas.json", ventas.toArray(new Venta[0]));
        }

        @Override
        public Cola<Pedido> pendientes() {
            return cola;
        }

        @Override
        public boolean confirmarEntregas(String sede, String[] ids, int acumulado) {
            if (rechazar) {
                return false;
            }
            Pedido[] grupo = new Pedido[ids.length];
            Venta[] ventasGrupo = new Venta[ids.length];
            for (int i = 0; i < ids.length; i++) {
                for (Pedido pedido : pedidos.toArray(new Pedido[0])) {
                    if (ids[i].equals(pedido.getId()) && sede.equals(pedido.getSede())
                            && (pedido.getEstado() == EstadoPedido.PENDIENTE || pedido.getEstado() == EstadoPedido.EN_RUTA)) {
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
            if (antesDeConfirmar != null) {
                antesDeConfirmar.run();
            }
            for (int i = 0; i < ids.length; i++) {
                grupo[i].setEstado(EstadoPedido.ENTREGADO);
                grupo[i].setTiempoTraslado(acumulado);
                ventasGrupo[i].setTiempoEntrega(acumulado);
            }
            guardar();
            confirmaciones += ids.length;
            return true;
        }
    }
}

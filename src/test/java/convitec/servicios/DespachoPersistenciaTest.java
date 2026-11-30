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
        despacho.despacharTodo();
        assertFalse(Files.exists(archivo()));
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
    void unRecorridoInterrumpidoSeCargaComoTerminado() {
        guardarFixture(new Recorrido[]{new Recorrido("ALA", "2026-11-27T11:00:00")});
        assertTrue(crear(new FuentePersistida(carpeta, "ALA")).recorridos()[0].isTerminado());
    }

    /** Pedidos y ventas guardados en archivos, para probar reinicios sin levantar PedidoService. */
    private static class FuentePersistida implements DespachoService.FuentePedidos {
        final Cola<Pedido> cola = new Cola<>();
        final ListaEnlazada<Pedido> pedidos = new ListaEnlazada<>();
        final ListaEnlazada<Venta> ventas = new ListaEnlazada<>();
        final AlmacenJson almacen;
        final String codigo;
        int confirmaciones;

        FuentePersistida(Path carpeta, String codigo) {
            this.codigo = codigo;
            almacen = new AlmacenJson(carpeta.toString());
            for (Pedido pedido : almacen.cargar("pedidos.json", Pedido[].class)) {
                pedidos.agregar(pedido);
                if (pedido.getEstado() == EstadoPedido.PENDIENTE) {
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
        public boolean confirmarEntregas(String[] ids, int acumulado) {
            for (String id : ids) {
                for (Pedido pedido : pedidos.toArray(new Pedido[0])) {
                    if (id.equals(pedido.getId())) {
                        pedido.setEstado(EstadoPedido.ENTREGADO);
                        pedido.setTiempoTraslado(acumulado);
                    }
                }
                for (Venta venta : ventas.toArray(new Venta[0])) {
                    if (id.equals(venta.getPedidoId())) {
                        venta.setTiempoEntrega(acumulado);
                    }
                }
            }
            guardar();
            confirmaciones += ids.length;
            return true;
        }
    }
}

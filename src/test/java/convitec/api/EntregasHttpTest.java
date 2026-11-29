package convitec.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import convitec.grafo.Dijkstra;
import convitec.grafo.Grafo;
import convitec.grafo.PlanificadorRutas;
import convitec.mensajeria.ClienteRabbit;
import convitec.modelo.Mensaje;
import convitec.modelo.NodoCatalogo;
import convitec.modelo.Producto;
import convitec.modelo.Sede;
import convitec.persistencia.AlmacenJson;
import convitec.servicios.DespachoService;
import convitec.servicios.EstadisticasService;
import convitec.servicios.InventarioService;
import convitec.servicios.PedidoService;
import convitec.servicios.PedidosParaDespacho;
import convitec.servicios.RelojVirtual;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class EntregasHttpTest {
    @TempDir Path temporal;
    private ServidorRest servidor;
    private HttpClient cliente;
    private URI api;

    @BeforeEach
    void iniciarSede() {
        Sede sede = new Sede("ALA", "Alajuela", "Alajuela", 7002);
        Grafo grafo = Grafo.cargar("config/rutas.json");
        NodoCatalogo producto = new NodoCatalogo(new Producto("P01", "Agua", "Botella", "Bebidas", 100), 1);
        producto.setExistencia(0, 5);
        String carpeta = temporal.resolve("ALA").toString();
        AlmacenJson almacen = new AlmacenJson(carpeta);
        // Todos los pedidos se abastecen localmente. Solo se sustituye la salida hacia otras sedes.
        ClienteRabbit canal = new ClienteRabbit("ALA") {
            @Override public void enviar(Mensaje mensaje) {
                assertEquals(Mensaje.TODOS, mensaje.getPara());
            }
        };
        InventarioService inventario = new InventarioService(new Sede[]{sede}, 0,
                new NodoCatalogo[]{producto}, canal, almacen);
        PedidoService pedidos = new PedidoService(inventario, canal,
                Dijkstra.calcular(grafo, "Alajuela")::alcanzable, almacen, 100);
        inventario.iniciar();
        pedidos.iniciar();
        DespachoService despacho = new DespachoService(sede, new PlanificadorRutas(grafo),
                new PedidosParaDespacho(pedidos), carpeta);
        RelojVirtual reloj = new RelojVirtual(despacho, Clock.fixed(Instant.ofEpochSecond(659), ZoneOffset.UTC));
        DatosReales datos = new DatosReales(grafo, inventario, pedidos, despacho, reloj);
        servidor = new ServidorRest(datos, new EstadisticasService(datos::ventas));
        int puerto = servidor.iniciar("127.0.0.1", 0);
        api = URI.create("http://127.0.0.1:" + puerto + "/api/");
        cliente = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @AfterEach
    void cerrarSede() {
        if (cliente != null) cliente.close();
        if (servidor != null) servidor.detener();
    }

    @Test
    void apiExponeElCaminoYLosTiemposDeLaEntregaReal() throws Exception {
        JsonObject sede = get("sede").getAsJsonObject();
        assertFalse(sede.get("datosFalsos").getAsBoolean());
        assertEquals(13, sede.getAsJsonArray("destinos").size());
        assertEquals("10:59", sede.get("horaVirtual").getAsString());
        String id = registrar("Heredia");
        assertEquals(1, get("pedidos/pendientes").getAsJsonArray().size());
        assertEquals(0, get("ventas").getAsJsonArray().size());
        assertEquals(0, get("estadisticas").getAsJsonObject().get("cantidadVentas").getAsInt());

        JsonObject entrega = post("entregas/siguiente", "").getAsJsonObject();
        JsonObject paso = entrega.getAsJsonObject("paso");
        assertEquals(JsonParser.parseString("[\"Alajuela\",\"Heredia\"]"), paso.get("camino"));
        assertEquals(id, paso.getAsJsonArray("pedidosEntregados").get(0).getAsString());
        assertEquals(20, paso.get("minutos").getAsInt());
        assertEquals(20, paso.get("tiempoAcumulado").getAsInt());
        JsonObject recorrido = get("entregas").getAsJsonArray().get(0).getAsJsonObject();
        assertEquals(entrega.get("recorrido"), recorrido);
        assertTrue(recorrido.get("terminado").getAsBoolean());
        assertEquals(20, recorrido.get("tiempoTotal").getAsInt());
        assertEquals("ENTREGADO", get("pedidos").getAsJsonArray().get(0).getAsJsonObject().get("estado").getAsString());
        assertEquals(0, get("pedidos/pendientes").getAsJsonArray().size());
        assertEquals(20, get("ventas").getAsJsonArray().get(0).getAsJsonObject().get("tiempoEntrega").getAsInt());
        assertEquals(5, get("estadisticas").getAsJsonObject().getAsJsonArray("peoresPedidos")
                .get(0).getAsJsonObject().get("rendimiento").getAsDouble());
    }

    @Test
    void ventaEntregadaEnLaSedeApareceConCeroMinutos() throws Exception {
        String id = registrar("Alajuela");
        assertEquals(0, get("ventas").getAsJsonArray().size());
        post("entregas/siguiente", "");
        JsonObject venta = get("ventas").getAsJsonArray().get(0).getAsJsonObject();
        assertEquals(id, venta.get("pedidoId").getAsString());
        assertEquals(0, venta.get("tiempoEntrega").getAsInt());
        JsonObject estadisticas = get("estadisticas").getAsJsonObject();
        assertEquals(1, estadisticas.get("cantidadVentas").getAsInt());
        assertEquals(0, estadisticas.getAsJsonArray("peoresPedidos").size());
    }

    private String registrar(String destino) throws Exception {
        String cuerpo = """
                {"destino":"%s","items":[{"codigo":"P01","cantidad":1}]}
                """.formatted(destino);
        JsonObject resultado = post("pedidos", cuerpo).getAsJsonObject();
        assertTrue(resultado.get("ok").getAsBoolean(), resultado.toString());
        return resultado.getAsJsonObject("pedido").get("id").getAsString();
    }

    private JsonElement get(String ruta) throws Exception {
        return consultar(HttpRequest.newBuilder(api.resolve(ruta)).GET());
    }

    private JsonElement post(String ruta, String cuerpo) throws Exception {
        return consultar(HttpRequest.newBuilder(api.resolve(ruta)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(cuerpo)));
    }

    private JsonElement consultar(HttpRequest.Builder solicitud) throws Exception {
        HttpResponse<String> respuesta = cliente.send(solicitud.timeout(Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, respuesta.statusCode(), respuesta.body());
        return JsonParser.parseString(respuesta.body());
    }
}

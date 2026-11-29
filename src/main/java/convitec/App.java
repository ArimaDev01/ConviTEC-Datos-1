package convitec;

import convitec.api.DatosFalsos;
import convitec.api.DatosReales;
import convitec.api.DatosSede;
import convitec.api.ServidorRest;
import convitec.grafo.Dijkstra;
import convitec.grafo.Grafo;
import convitec.grafo.PlanificadorRutas;
import convitec.mensajeria.ClienteRabbit;
import convitec.persistencia.Config;
import convitec.servicios.DespachoService;
import convitec.servicios.EstadisticasService;
import convitec.servicios.InventarioService;
import convitec.servicios.PedidoService;
import convitec.servicios.PedidosParaDespacho;
import convitec.servicios.RelojVirtual;

/**
 * Punto de entrada: arranca UNA sede.
 *
 * <pre>
 *   java -jar target/convitec.jar ALA             usa la carpeta config/
 *   java -jar target/convitec.jar ALA otraConfig  usa otra carpeta de configuración
 *   java -jar target/convitec.jar ALA --demo      datos falsos en memoria, sin archivos ni RabbitMQ
 * </pre>
 *
 * El arranque normal recupera los datos de la sede y conecta RabbitMQ antes de atender pedidos.
 */
public final class App {

    private static final String USO = "Uso: java -jar convitec.jar <SEDE> [carpetaConfig | --demo]   (SEDE: LIB, ALA, SJO, LIM)";

    private App() {
    }

    public static void main(String[] args) {
        if (args.length < 1 || args[0].isBlank()) {
            System.err.println(USO);
            System.exit(1);
        }
        String codigo = args[0].trim().toUpperCase();
        boolean demo = args.length > 1 && args[1].equals("--demo");
        String carpetaConfig = args.length > 1 && !demo ? args[1] : "config";

        try {
            if (demo) {
                arrancarDemo(codigo);
            } else {
                arrancar(codigo, carpetaConfig);
            }
        } catch (RuntimeException e) {
            System.err.println("No se pudo arrancar la sede " + codigo + ": " + e.getMessage());
            System.err.println("Para probar solo la página: java -jar convitec.jar " + codigo + " --demo");
            System.exit(1);
        }
    }

    private static void arrancar(String codigo, String carpetaConfig) {
        Config config = Config.cargar(carpetaConfig, codigo);
        Grafo grafo = Grafo.cargar(config.getRutaRutas());
        var rutasDesdeSede = Dijkstra.calcular(grafo, config.getSedeActual().getUbicacion());
        ClienteRabbit rabbit = new ClienteRabbit(codigo);
        InventarioService inventario = InventarioService.crear(config, rabbit);
        PedidoService pedidos = PedidoService.crear(config, inventario, rabbit, rutasDesdeSede::alcanzable);
        DespachoService despacho = DespachoService.crear(config, new PlanificadorRutas(grafo),
                new PedidosParaDespacho(pedidos));
        RelojVirtual reloj = RelojVirtual.crear(config, despacho);
        DatosSede datos = new DatosReales(grafo, inventario, pedidos, despacho, reloj);
        ServidorRest servidor = crearServidor(datos);
        int puerto = config.getSedeActual().getPuerto();
        Runnable cerrar = () -> {
            reloj.detener();
            try {
                servidor.detener();
            } finally {
                rabbit.cerrar();
            }
        };
        try {
            // El consumidor toma este monitor para copiar sus manejadores. Los mensajes
            // durables que ya esperan en Rabbit deben llegar también al inventario.
            synchronized (rabbit) {
                rabbit.conectar(config);
                inventario.iniciar();
            }
            pedidos.iniciar();
            servidor.iniciar(puerto);
            reloj.iniciar();
            Runtime.getRuntime().addShutdownHook(new Thread(cerrar, "convitec-cierre-" + codigo));
        } catch (RuntimeException e) {
            try {
                cerrar.run();
            } catch (RuntimeException errorAlCerrar) {
                e.addSuppressed(errorAlCerrar);
            }
            throw e;
        }
        anunciar(datos, puerto);
    }

    private static void arrancarDemo(String codigo) {
        DatosFalsos datos = new DatosFalsos(codigo);
        int puerto = puertoDemo(datos);
        ServidorRest servidor = crearServidor(datos);
        servidor.iniciar(puerto);
        Runtime.getRuntime().addShutdownHook(new Thread(servidor::detener));
        anunciar(datos, puerto);
    }

    private static ServidorRest crearServidor(DatosSede datos) {
        return new ServidorRest(datos, new EstadisticasService(datos::ventas));
    }

    private static void anunciar(DatosSede datos, int puerto) {
        System.out.println("Sede " + datos.info().getCodigo() + " (" + datos.info().getNombre()
                + ") lista en http://localhost:" + puerto + (datos.info().isDatosFalsos() ? "  [datos falsos]" : ""));
    }

    private static int puertoDemo(DatosSede datos) {
        var info = datos.info();
        return info.getSedes()[info.getIndice()].getPuerto();
    }
}

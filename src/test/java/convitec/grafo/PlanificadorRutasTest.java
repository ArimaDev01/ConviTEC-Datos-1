package convitec.grafo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PlanificadorRutasTest {

    @TempDir
    Path temporales;

    private Grafo cargarReal() {
        return Grafo.cargar(Path.of("config", "rutas.json").toString());
    }

    private Grafo cargarTemporal(String contenido) throws IOException {
        Path archivo = temporales.resolve("rutas.json");
        Files.writeString(archivo, contenido, StandardCharsets.UTF_8);
        return Grafo.cargar(archivo.toString());
    }

    private void comprobarSeleccion(Grafo grafo, PlanificadorRutas.Seleccion seleccion,
                                     String origen, String destino, int distancia, String... camino) {
        assertNotNull(seleccion);
        assertEquals(destino, seleccion.getDestino());
        assertEquals(distancia, seleccion.getDistancia());
        assertArrayEquals(camino, seleccion.getCamino());
        assertEquals(origen, camino[0]);
        assertEquals(destino, camino[camino.length - 1]);
        long suma = 0;
        for (int i = 1; i < camino.length; i++) {
            int peso = grafo.peso(grafo.indiceDe(camino[i - 1]), grafo.indiceDe(camino[i]));
            assertTrue(peso > 0, "Cada paso debe usar una conexión existente");
            suma += peso;
        }
        assertEquals((long) distancia, suma);
    }

    @Test
    void seleccionaHerediaEntreHerediaOrotinaYTurrialbaDesdeAlajuela() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela",
                new String[]{"Heredia", "Orotina", "Turrialba"});
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");
    }

    @Test
    void seleccionaElMasCercanoAunqueSeaElUltimoDelArreglo() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela",
                new String[]{"Turrialba", "Orotina", "Heredia"});
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");
    }

    @Test
    void siguientesSeleccionesRecalculanDesdeHerediaYLuegoOrotina() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion primera = planificador.seleccionar("Alajuela",
                new String[]{"Heredia", "Orotina", "Turrialba"});
        comprobarSeleccion(grafo, primera, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");

        PlanificadorRutas.Seleccion segunda = planificador.seleccionar(primera.getDestino(),
                new String[]{"Orotina", "Turrialba"});
        comprobarSeleccion(grafo, segunda, "Heredia", "Orotina", 75, "Heredia", "Alajuela", "Orotina");

        PlanificadorRutas.Seleccion tercera = planificador.seleccionar(segunda.getDestino(),
                new String[]{"Turrialba"});
        comprobarSeleccion(grafo, tercera, "Orotina", "Turrialba", 195,
                "Orotina", "Alajuela", "San José", "Cartago", "Paraíso", "Turrialba");
        assertEquals(290, primera.getDistancia() + segunda.getDistancia() + tercera.getDistancia());
        assertNull(planificador.seleccionar(tercera.getDestino(), new String[0]));
    }

    @Test
    void actualizarLaUbicacionPuedeCambiarElOrdenDePreferencia() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion desdeSede = planificador.seleccionar("Alajuela",
                new String[]{"Cartago", "Orotina"});
        comprobarSeleccion(grafo, desdeSede, "Alajuela", "Orotina", 55, "Alajuela", "Orotina");

        PlanificadorRutas.Seleccion primera = planificador.seleccionar("Alajuela",
                new String[]{"Cartago", "Orotina", "Heredia"});
        assertNotNull(primera);
        assertEquals("Heredia", primera.getDestino());
        PlanificadorRutas.Seleccion desdeHeredia = planificador.seleccionar(primera.getDestino(),
                new String[]{"Cartago", "Orotina"});
        comprobarSeleccion(grafo, desdeHeredia, "Heredia", "Cartago", 65, "Heredia", "San José", "Cartago");
    }

    @Test
    void destinosRepetidosNoCambianElDestinoNiSuTiempo() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela",
                new String[]{"Orotina", "Heredia", "Heredia", "Turrialba"});
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");
    }

    @Test
    void unArregloConUnSoloDestinoRepetidoProduceUnaSeleccion() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela",
                new String[]{"Heredia", "Heredia", "Heredia"});
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");
    }

    @Test
    void descartaInalcanzablesAntesDeSeleccionarUnDestinoValido() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela",
                new String[]{"Cañas", "Liberia", "Heredia"});
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");
    }

    @Test
    void todosLosDestinosInalcanzablesDevuelvenNull() {
        PlanificadorRutas planificador = new PlanificadorRutas(cargarReal());
        assertNull(planificador.seleccionar("San José", new String[]{"Cañas", "Liberia"}));
    }

    @Test
    void ausenciaDePendientesDevuelveNull() {
        PlanificadorRutas planificador = new PlanificadorRutas(cargarReal());
        assertNull(planificador.seleccionar("Alajuela", new String[0]));
    }

    @Test
    void destinoIgualALaUbicacionActualTienePrioridadConTiempoCero() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela",
                new String[]{"Heredia", "Alajuela"});
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Alajuela", 0, "Alajuela");
    }

    @Test
    void empatesRespetanElOrdenDePendientesEnLugarDeLosIndicesDelGrafo() throws IOException {
        Grafo grafo = cargarTemporal("""
                [
                  {"origen": "A", "destino": "B", "tiempo": 10},
                  {"origen": "A", "destino": "C", "tiempo": 10}
                ]
                """);
        assertTrue(grafo.indiceDe("B") < grafo.indiceDe("C"));
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        comprobarSeleccion(grafo, planificador.seleccionar("A", new String[]{"C", "B"}),
                "A", "C", 10, "A", "C");
        comprobarSeleccion(grafo, planificador.seleccionar("A", new String[]{"B", "C"}),
                "A", "B", 10, "A", "B");
    }

    @Test
    void destinosInexistentesSeDescartanSinOcultarLosValidos() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela",
                new String[]{"No existe", "Heredia"});
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");
    }

    @Test
    void entradasNulasVaciasOEnBlancoSeDescartan() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela",
                new String[]{null, "", "   ", "Heredia"});
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");
    }

    @Test
    void todosLosDestinosInvalidosDevuelvenNull() {
        PlanificadorRutas planificador = new PlanificadorRutas(cargarReal());
        assertNull(planificador.seleccionar("Alajuela", new String[]{"No existe", null, "", "   "}));
    }

    @Test
    void grafoNuloLanzaExcepcionDeArgumento() {
        assertThrows(IllegalArgumentException.class, () -> new PlanificadorRutas(null));
    }

    @Test
    void ubicacionActualInexistenteSeRechazaInclusoSinPendientes() {
        PlanificadorRutas planificador = new PlanificadorRutas(cargarReal());
        assertThrows(IllegalArgumentException.class,
                () -> planificador.seleccionar("No existe", new String[]{"Heredia"}));
        assertThrows(IllegalArgumentException.class,
                () -> planificador.seleccionar("No existe", new String[0]));
    }

    @Test
    void ubicacionActualNulaVaciaOEnBlancoSeRechaza() {
        PlanificadorRutas planificador = new PlanificadorRutas(cargarReal());
        assertThrows(IllegalArgumentException.class,
                () -> planificador.seleccionar(null, new String[]{"Heredia"}));
        assertThrows(IllegalArgumentException.class,
                () -> planificador.seleccionar("", new String[]{"Heredia"}));
        assertThrows(IllegalArgumentException.class,
                () -> planificador.seleccionar("   ", new String[]{"Heredia"}));
    }

    @Test
    void arregloDePendientesNuloLanzaExcepcionDeArgumento() {
        PlanificadorRutas planificador = new PlanificadorRutas(cargarReal());
        assertThrows(IllegalArgumentException.class, () -> planificador.seleccionar("Alajuela", null));
    }

    @Test
    void seleccionarNoModificaElArregloDePendientes() {
        PlanificadorRutas planificador = new PlanificadorRutas(cargarReal());
        String[] pendientes = {"Turrialba", "Heredia", null, "Heredia", "Orotina"};
        planificador.seleccionar("Alajuela", pendientes);
        assertArrayEquals(new String[]{"Turrialba", "Heredia", null, "Heredia", "Orotina"}, pendientes);
    }

    @Test
    void elCaminoDevueltoEsUnaCopia() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Alajuela", new String[]{"Paraíso"});
        assertNotNull(seleccion);
        String[] copia = seleccion.getCamino();
        copia[0] = "Alterado";
        copia[1] = null;
        assertNotSame(copia, seleccion.getCamino());
        comprobarSeleccion(grafo, seleccion, "Alajuela", "Paraíso", 95,
                "Alajuela", "San José", "Cartago", "Paraíso");
    }

    @Test
    void seleccionesPosterioresNoCambianLosResultadosAnteriores() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion primera = planificador.seleccionar("Alajuela", new String[]{"Heredia"});
        PlanificadorRutas.Seleccion segunda = planificador.seleccionar("Heredia", new String[]{"Orotina"});
        comprobarSeleccion(grafo, segunda, "Heredia", "Orotina", 75, "Heredia", "Alajuela", "Orotina");
        comprobarSeleccion(grafo, primera, "Alajuela", "Heredia", 20, "Alajuela", "Heredia");
    }

    @Test
    void puedeSeleccionarDentroDelComponenteAislado() {
        Grafo grafo = cargarReal();
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion seleccion = planificador.seleccionar("Cañas",
                new String[]{"San José", "Liberia"});
        comprobarSeleccion(grafo, seleccion, "Cañas", "Liberia", 65, "Cañas", "Liberia");
    }

    @Test
    void admiteUnaDistanciaExactamenteIgualAlMaximoInt() throws IOException {
        Grafo grafo = cargarTemporal("""
                [{"origen": "A", "destino": "B", "tiempo": 2147483647}]
                """);
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        comprobarSeleccion(grafo, planificador.seleccionar("A", new String[]{"B"}),
                "A", "B", Integer.MAX_VALUE, "A", "B");
    }

    @Test
    void propagaElDesbordamientoDetectadoPorDijkstra() throws IOException {
        Grafo grafo = cargarTemporal("""
                [
                  {"origen": "A", "destino": "B", "tiempo": 2147483647},
                  {"origen": "B", "destino": "C", "tiempo": 1}
                ]
                """);
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        assertThrows(ArithmeticException.class, () -> planificador.seleccionar("A", new String[]{"C"}));
    }

    @Test
    void sinPendientesNoEjecutaUnCalculoQuePodriaDesbordar() throws IOException {
        Grafo grafo = cargarTemporal("""
                [
                  {"origen": "A", "destino": "B", "tiempo": 2147483647},
                  {"origen": "B", "destino": "C", "tiempo": 1}
                ]
                """);
        assertNull(new PlanificadorRutas(grafo).seleccionar("A", new String[0]));
    }

    @Test
    void laSeleccionVorazNoGarantizaElRecorridoGlobalMasCorto() throws IOException {
        Grafo grafo = cargarTemporal("""
                [
                  {"origen": "S", "destino": "A", "tiempo": 2},
                  {"origen": "S", "destino": "B", "tiempo": 3},
                  {"origen": "S", "destino": "C", "tiempo": 4},
                  {"origen": "A", "destino": "B", "tiempo": 3},
                  {"origen": "A", "destino": "C", "tiempo": 4},
                  {"origen": "B", "destino": "C", "tiempo": 7}
                ]
                """);
        PlanificadorRutas planificador = new PlanificadorRutas(grafo);
        PlanificadorRutas.Seleccion primera = planificador.seleccionar("S", new String[]{"A", "B", "C"});
        assertNotNull(primera);
        assertEquals("A", primera.getDestino());
        PlanificadorRutas.Seleccion segunda = planificador.seleccionar(primera.getDestino(), new String[]{"B", "C"});
        assertNotNull(segunda);
        assertEquals("B", segunda.getDestino());
        PlanificadorRutas.Seleccion tercera = planificador.seleccionar(segunda.getDestino(), new String[]{"C"});
        assertNotNull(tercera);
        int voraz = primera.getDistancia() + segunda.getDistancia() + tercera.getDistancia();

        // Basta exhibir otra alternativa mejor; no implementamos un optimizador global.
        int alternativa = Dijkstra.calcular(grafo, "S").distancia("B")
                + Dijkstra.calcular(grafo, "B").distancia("A")
                + Dijkstra.calcular(grafo, "A").distancia("C");
        assertEquals(12, voraz);
        assertEquals(10, alternativa);
        assertTrue(voraz > alternativa);
    }
}

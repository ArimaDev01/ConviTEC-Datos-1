package convitec.grafo;

/**
 * Selecciona de forma voraz el siguiente destino pendiente más cercano.
 * No administra pedidos ni acumula un recorrido: cada llamada recibe la ubicación actual.
 */
public class PlanificadorRutas {

    private final Grafo grafo;

    /** @throws IllegalArgumentException si el grafo es null */
    public PlanificadorRutas(Grafo grafo) {
        if (grafo == null) {
            throw new IllegalArgumentException("El planificador necesita un grafo");
        }
        this.grafo = grafo;
    }

    /**
     * Ejecuta Dijkstra una sola vez y compara los destinos pendientes con ese resultado.
     * Los destinos desconectados, inexistentes, null o en blanco se descartan.
     * Los repetidos no agregan costo; en empates gana el primero del arreglo recibido.
     * Un destino igual a la ubicación actual puede seleccionarse con distancia cero.
     * No modifica el arreglo ni guarda una ubicación actual entre llamadas.
     *
     * @return destino, distancia en minutos y camino, o null si no hay candidato alcanzable;
     *         con un arreglo vacío valida el origen y retorna null sin ejecutar Dijkstra
     * @throws IllegalArgumentException si la ubicación actual no existe o el arreglo es null
     * @throws ArithmeticException si Dijkstra detecta una distancia mínima fuera del rango int
     */
    public Seleccion seleccionar(String ubicacionActual, String[] destinosPendientes) {
        if (destinosPendientes == null) {
            throw new IllegalArgumentException("El arreglo de destinos pendientes no puede ser null");
        }
        if (grafo.indiceDe(ubicacionActual) == -1) {
            throw new IllegalArgumentException("La ubicación actual '" + ubicacionActual
                    + "' no existe en el grafo");
        }
        if (destinosPendientes.length == 0) {
            return null;
        }

        ResultadoDijkstra resultado = Dijkstra.calcular(grafo, ubicacionActual);
        String elegido = null;
        int menorDistancia = ResultadoDijkstra.INALCANZABLE;
        for (String destino : destinosPendientes) {
            int distancia = resultado.distancia(destino);
            if (distancia != ResultadoDijkstra.INALCANZABLE
                    && (elegido == null || distancia < menorDistancia)) {
                elegido = destino;
                menorDistancia = distancia;
            }
        }
        if (elegido == null) {
            return null;
        }
        return new Seleccion(elegido, menorDistancia, resultado.camino(elegido));
    }

    /** Datos de una sola selección; no implica que el destino ya haya sido entregado. */
    public static final class Seleccion {
        private final String destino;
        private final int distancia;
        private final String[] camino;

        private Seleccion(String destino, int distancia, String[] camino) {
            this.destino = destino;
            this.distancia = distancia;
            this.camino = new String[camino.length];
            for (int i = 0; i < camino.length; i++) {
                this.camino[i] = camino[i];
            }
        }

        public String getDestino() {
            return destino;
        }

        /** Tiempo mínimo desde la ubicación actual hasta el destino seleccionado. */
        public int getDistancia() {
            return distancia;
        }

        /** Copia del camino, incluidos la ubicación de partida y el destino. */
        public String[] getCamino() {
            String[] copia = new String[camino.length];
            for (int i = 0; i < camino.length; i++) {
                copia[i] = camino[i];
            }
            return copia;
        }
    }
}

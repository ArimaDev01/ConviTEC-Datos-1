package convitec.grafo;

/** Caminos mínimos con la matriz del grafo, en O(V²). */
public class Dijkstra {

    private Dijkstra() {
    }

    /**
     * Distancias y predecesores desde el origen. La distancia -1 significa inalcanzable.
     * En empates se procesa primero el índice menor.
     *
     * @throws IllegalArgumentException si el grafo es null o el origen no existe
     */
    public static ResultadoDijkstra calcular(Grafo g, String origen) {
        if (g == null) {
            throw new IllegalArgumentException("El grafo no puede ser null");
        }
        int indiceOrigen = g.indiceDe(origen);
        if (indiceOrigen < 0) {
            throw new IllegalArgumentException("El origen '" + origen + "' no existe en el grafo");
        }

        String[] nombres = g.lugares();
        int cantidad = nombres.length;
        int[] dist = new int[cantidad];
        int[] prev = new int[cantidad];
        boolean[] visitado = new boolean[cantidad];
        for (int i = 0; i < cantidad; i++) {
            dist[i] = ResultadoDijkstra.INALCANZABLE;
            prev[i] = -1;
        }
        dist[indiceOrigen] = 0;

        for (int paso = 0; paso < cantidad; paso++) {
            int actual = menorNoVisitado(dist, visitado);
            if (actual == -1) {
                break; // lo que queda no se puede alcanzar
            }
            visitado[actual] = true;
            for (int vecino = 0; vecino < cantidad; vecino++) {
                int peso = g.peso(actual, vecino);
                if (visitado[vecino] || peso == Grafo.SIN_CONEXION) {
                    continue;
                }
                int candidata = dist[actual] + peso;
                if (dist[vecino] == ResultadoDijkstra.INALCANZABLE || candidata < dist[vecino]) {
                    dist[vecino] = candidata;
                    prev[vecino] = actual;
                }
            }
        }
        return new ResultadoDijkstra(nombres, indiceOrigen, dist, prev);
    }

    /** El vértice no visitado con menor distancia conocida, o -1 si no queda ninguno alcanzable. */
    private static int menorNoVisitado(int[] dist, boolean[] visitado) {
        int menor = -1;
        for (int i = 0; i < dist.length; i++) {
            if (!visitado[i] && dist[i] != ResultadoDijkstra.INALCANZABLE
                    && (menor == -1 || dist[i] < dist[menor])) {
                menor = i;
            }
        }
        return menor;
    }
}

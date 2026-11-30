package convitec.grafo;

/** Resultado de Dijkstra desde un origen: distancias y caminos. */
public class ResultadoDijkstra {

    /** Distancia de un destino inalcanzable o inexistente; ninguna distancia válida es negativa. */
    public static final int INALCANZABLE = -1;

    private final String[] nombres;
    private final int origen;
    private final int[] distancias;
    private final int[] predecesores;

    ResultadoDijkstra(String[] nombres, int origen, int[] distancias, int[] predecesores) {
        this.nombres = nombres;
        this.origen = origen;
        this.distancias = distancias;
        this.predecesores = predecesores;
    }

    /** Minutos mínimos hasta el destino, o INALCANZABLE si no hay camino o no existe. */
    public int distancia(String destino) {
        int indice = indiceDe(destino);
        return indice == -1 ? INALCANZABLE : distancias[indice];
    }

    /** Indica si existe un camino; devuelve false para destinos inexistentes, null o en blanco. */
    public boolean alcanzable(String destino) {
        return distancia(destino) != INALCANZABLE;
    }

    /**
     * Devuelve un arreglo nuevo con el origen, los intermediarios y el destino, en orden.
     * Para el origen devuelve un solo nombre. Para destinos inalcanzables, inexistentes,
     * null o en blanco devuelve un arreglo vacío, nunca un camino inventado ni null.
     */
    public String[] camino(String destino) {
        int indice = indiceDe(destino);
        if (indice == -1 || distancias[indice] == INALCANZABLE) {
            return new String[0];
        }

        // Primero contamos la cadena para reservar solo las posiciones necesarias.
        int longitud = 1;
        for (int actual = indice; actual != origen; actual = predecesores[actual]) {
            longitud++;
        }

        // La cadena se recorre hacia atrás, pero el arreglo se llena de derecha a izquierda.
        String[] camino = new String[longitud];
        int actual = indice;
        for (int i = longitud - 1; i >= 0; i--) {
            camino[i] = nombres[actual];
            actual = predecesores[actual];
        }
        return camino;
    }

    private int indiceDe(String destino) {
        for (int i = 0; i < nombres.length; i++) {
            if (nombres[i].equals(destino)) {
                return i;
            }
        }
        return -1;
    }
}

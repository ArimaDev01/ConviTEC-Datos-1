package convitec.servicios;

/**
 * Pregunta a la parte de rutas (P2) si se puede llegar a un destino desde esta sede.
 *
 * App proporciona el método alcanzable del resultado calculado desde la sede.
 */
@FunctionalInterface
public interface VerificadorRutas {
    boolean esAlcanzable(String destino);
}

package convitec.servicios;

/** Doble aislado de las pruebas de registro de pedidos. */
public class RutasFalsas implements VerificadorRutas {
    @Override
    public boolean esAlcanzable(String destino) {
        return destino != null && !destino.isBlank() && !destino.equals("Liberia") && !destino.equals("Cañas");
    }
}

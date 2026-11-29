package convitec.servicios;

import convitec.estructuras.Cola;
import convitec.modelo.EstadoPedido;
import convitec.modelo.Pedido;
import convitec.modelo.Venta;

import java.io.IOException;
import java.io.UncheckedIOException;

/** Conecta el despacho con el historial, las ventas y la cola de la sede que administra P3. */
public final class PedidosParaDespacho implements DespachoService.FuentePedidos {
    private final PedidoService pedidos;

    public PedidosParaDespacho(PedidoService pedidos) {
        if (pedidos == null) {
            throw new IllegalArgumentException("Se necesita el servicio de pedidos de la sede");
        }
        this.pedidos = pedidos;
    }

    @Override
    public Cola<Pedido> pendientes() {
        return pedidos.pendientes();
    }

    /**
     * Valida el lote completo antes de actualizarlo y guarda una vez por visita. El candado
     * es el mismo que utiliza P3 para consultar y guardar sus historiales. Si falla una
     * escritura se restaura la memoria y se propaga el error: los dos archivos pueden requerir
     * conciliación aunque cada reemplazo individual sea atómico.
     */
    @Override
    public boolean confirmarEntregas(String codigoSede, String[] ids, int tiempoAcumulado) {
        if (codigoSede == null || codigoSede.isBlank() || ids == null || ids.length == 0 || tiempoAcumulado < 0) {
            return false;
        }
        synchronized (pedidos) {
            Pedido[] historial = pedidos.pedidos();
            Venta[] ventas = pedidos.ventas();
            Entrega[] grupo = new Entrega[ids.length];
            for (int i = 0; i < ids.length; i++) {
                String id = ids[i];
                if (id == null || id.isBlank()) {
                    return false;
                }
                Pedido pedido = pedidoUnico(historial, id);
                Venta venta = ventaUnica(ventas, id);
                if (pedido == null || venta == null || pedido.isMostrador() || venta.isMostrador()
                        || !codigoSede.equals(pedido.getSede()) || !codigoSede.equals(venta.getSede())
                        || (pedido.getEstado() != EstadoPedido.PENDIENTE && pedido.getEstado() != EstadoPedido.EN_RUTA)) {
                    return false;
                }
                for (int anterior = 0; anterior < i; anterior++) {
                    if (grupo[anterior].pedido == pedido) {
                        return false;
                    }
                }
                grupo[i] = new Entrega(pedido, venta, pedido.getEstado(), pedido.getTiempoTraslado(), venta.getTiempoEntrega());
            }
            for (Entrega entrega : grupo) {
                entrega.pedido.setEstado(EstadoPedido.ENTREGADO);
                entrega.pedido.setTiempoTraslado(tiempoAcumulado);
                entrega.venta.setTiempoEntrega(tiempoAcumulado);
            }
            try {
                pedidos.guardar();
            } catch (RuntimeException error) {
                for (Entrega entrega : grupo) {
                    entrega.pedido.setEstado(entrega.estadoAnterior);
                    entrega.pedido.setTiempoTraslado(entrega.trasladoAnterior);
                    entrega.venta.setTiempoEntrega(entrega.tiempoVentaAnterior);
                }
                if (error instanceof UncheckedIOException falloDeArchivo) {
                    throw falloDeArchivo;
                }
                // Un fallo de serialización también puede ocurrir después de escribir pedidos.json.
                throw new UncheckedIOException(new IOException("No se pudo guardar el lote de entregas", error));
            }
            return true;
        }
    }

    private static Pedido pedidoUnico(Pedido[] historial, String id) {
        Pedido encontrado = null;
        for (Pedido pedido : historial) {
            if (id.equals(pedido.getId())) {
                if (encontrado != null) {
                    return null;
                }
                encontrado = pedido;
            }
        }
        return encontrado;
    }

    private static Venta ventaUnica(Venta[] ventas, String id) {
        Venta encontrada = null;
        for (Venta venta : ventas) {
            if (id.equals(venta.getPedidoId())) {
                if (encontrada != null) {
                    return null;
                }
                encontrada = venta;
            }
        }
        return encontrada;
    }

    private record Entrega(Pedido pedido, Venta venta, EstadoPedido estadoAnterior,
                           int trasladoAnterior, int tiempoVentaAnterior) { }
}

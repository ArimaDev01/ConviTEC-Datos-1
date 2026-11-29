package convitec.api;

import convitec.estructuras.ArbolAVL;
import convitec.estructuras.ListaEnlazada;
import convitec.grafo.Grafo;
import convitec.modelo.EstadoPedido;
import convitec.modelo.LineaPedido;
import convitec.modelo.NodoCatalogo;
import convitec.modelo.PasoRecorrido;
import convitec.modelo.Pedido;
import convitec.modelo.Recorrido;
import convitec.modelo.ResultadoPedido;
import convitec.modelo.Venta;
import convitec.servicios.DespachoService;
import convitec.servicios.InventarioService;
import convitec.servicios.PedidoService;
import convitec.servicios.RelojVirtual;

/** Conecta los servicios de una sola sede con las rutas REST de P4. */
public final class DatosReales implements DatosSede {
    private final Grafo grafo;
    private final InventarioService inventario;
    private final PedidoService pedidos;
    private final DespachoService despacho;
    private final RelojVirtual reloj;

    public DatosReales(Grafo grafo, InventarioService inventario, PedidoService pedidos,
                       DespachoService despacho, RelojVirtual reloj) {
        this.grafo = grafo;
        this.inventario = inventario;
        this.pedidos = pedidos;
        this.despacho = despacho;
        this.reloj = reloj;
    }

    @Override
    public InfoSede info() {
        return new InfoSede(inventario.getSedeLocal(), inventario.getIndiceLocal(), inventario.getSedes(),
                grafo.lugares(), reloj.horaVirtual(), false);
    }

    @Override
    public NodoCatalogo[] catalogo() {
        return inventario.productos();
    }

    @Override
    public void agregarUnidades(String codigo, int cantidad) {
        inventario.agregarUnidades(codigo, cantidad);
    }

    @Override
    public ResultadoPedido registrarPedido(String destino, boolean mostrador, LineaPedido[] items) {
        return pedidos.registrar(destino, mostrador, items);
    }

    @Override
    public Pedido[] pedidos() {
        return pedidos.pedidos();
    }

    @Override
    public Pedido[] pendientes() {
        return pedidos.pendientesArreglo();
    }

    @Override
    public PasoRecorrido siguientePaso() {
        return despacho.siguientePaso();
    }

    @Override
    public Recorrido[] recorridos() {
        return despacho.recorridos();
    }

    /** P3 registra la venta al confirmar. La página y sus estadísticas muestran las entregadas. */
    @Override
    public Venta[] ventas() {
        synchronized (pedidos) {
            ArbolAVL<Pedido> entregados = new ArbolAVL<>();
            for (Pedido pedido : pedidos.pedidos()) {
                if (pedido.getEstado() == EstadoPedido.ENTREGADO) {
                    entregados.insertar(pedido.getId(), pedido);
                }
            }
            ListaEnlazada<Venta> resultado = new ListaEnlazada<>();
            for (Venta venta : pedidos.ventas()) {
                if (entregados.contiene(venta.getPedidoId())) {
                    resultado.agregar(venta);
                }
            }
            return resultado.toArray(new Venta[0]);
        }
    }
}

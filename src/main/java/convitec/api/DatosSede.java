package convitec.api;

import convitec.estructuras.ListaEnlazada;
import convitec.grafo.Grafo;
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

/** Lo que la API necesita de una sede: junta sus servicios en un solo lugar. */
public final class DatosSede {
    private final Grafo grafo;
    private final InventarioService inventario;
    private final PedidoService pedidos;
    private final DespachoService despacho;
    private final RelojVirtual reloj;

    public DatosSede(Grafo grafo, InventarioService inventario, PedidoService pedidos,
                       DespachoService despacho, RelojVirtual reloj) {
        this.grafo = grafo;
        this.inventario = inventario;
        this.pedidos = pedidos;
        this.despacho = despacho;
        this.reloj = reloj;
    }

    public InfoSede info() {
        return new InfoSede(inventario.getSedeLocal(), inventario.getIndiceLocal(), inventario.getSedes(),
                grafo.lugares(), reloj.horaVirtual());
    }

    /** Cada conexión directa del grafo una sola vez, para dibujar el mapa. */
    public Respuestas.Ruta[] rutas() {
        String[] lugares = grafo.lugares();
        ListaEnlazada<Respuestas.Ruta> rutas = new ListaEnlazada<>();
        for (int a = 0; a < lugares.length; a++) {
            for (int b = a + 1; b < lugares.length; b++) {
                if (grafo.peso(a, b) != Grafo.SIN_CONEXION) {
                    rutas.agregar(new Respuestas.Ruta(lugares[a], lugares[b], grafo.peso(a, b)));
                }
            }
        }
        return rutas.toArray(new Respuestas.Ruta[0]);
    }

    public NodoCatalogo[] catalogo() {
        return inventario.productos();
    }

    public void agregarUnidades(String codigo, int cantidad) {
        inventario.agregarUnidades(codigo, cantidad);
    }

    public ResultadoPedido registrarPedido(String destino, boolean mostrador, LineaPedido[] items) {
        return pedidos.registrar(destino, mostrador, items);
    }

    public Pedido[] pedidos() {
        return pedidos.pedidos();
    }

    public Pedido[] pendientes() {
        return pedidos.pendientesArreglo();
    }

    public PasoRecorrido siguientePaso() {
        return despacho.siguientePaso();
    }

    public Recorrido[] recorridos() {
        return despacho.recorridos();
    }

    /** La venta se registra al confirmar el pedido. */
    public Venta[] ventas() {
        return pedidos.ventas();
    }
}

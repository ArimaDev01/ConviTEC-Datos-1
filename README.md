# ConviTEC — Inventario distribuido y sistema de pedidos

Proyecto 2 del curso CE1103 Algoritmos y Estructuras de Datos I — Instituto Tecnológico de Costa Rica.

ConviTEC simula una cadena de tiendas de conveniencia con cuatro sedes (Liberia, Alajuela, San José y Limón).
Cada sede es una instancia independiente de la aplicación: tiene su propio servidor web, su inventario y sus
pedidos en archivos locales, y se comunica con las demás únicamente por mensajes de RabbitMQ.

## Requisitos

| Herramienta | Versión | Para qué |
|---|---|---|
| JDK | 26 | compilar y ejecutar |
| Maven | 3.9 o superior | dependencias, pruebas y el `.jar` |
| RabbitMQ | 3.13 o superior | mensajes entre sedes (solo en una de las computadoras) |
| Navegador | cualquiera reciente | la página de cada sede |

Dependencias (las baja Maven): Javalin (servidor web y API REST), Gson (JSON), amqp-client (RabbitMQ) y JUnit 5.
Ninguna estructura de datos del proyecto usa colecciones del lenguaje: listas, colas, árbol AVL, grafo y
ordenamiento están implementados en `convitec.estructuras` y `convitec.grafo`.

## Compilar y probar

```bash
mvn test          # corre todas las pruebas
mvn package       # genera target/convitec.jar con todas las dependencias
```

Antes de cada Pull Request este comando debe salir vacío (detecta colecciones nativas y `sort()`, prohibidos):

```bash
grep -rn "ArrayList\|HashMap\|LinkedList\|List<\|Map<\|Set<\|\.sort(\|stream()" src/main
```

## Configuración

Todo está en la carpeta `config/`:

| Archivo | Contenido |
|---|---|
| `sedes.json` | código, nombre, ubicación en el grafo y puerto web de cada sede (LIB 7001, ALA 7002, SJO 7003, LIM 7004) |
| `rutas.json` | rutas de distribución: origen, destino, código de ruta y tiempo en minutos |
| `productos.json` | catálogo inicial con la existencia de cada producto en cada sede |
| `app.json` | host, puerto, usuario y clave de RabbitMQ, y la carpeta de datos (`data/` por defecto) |

Cada sede guarda sus archivos en `data/<CODIGO>/` (por ejemplo `data/ALA/`) y los vuelve a cargar al arrancar.

## Ejecutar

Una sede por terminal, indicando su código:

```bash
java -jar target/convitec.jar ALA
```

Luego se abre `http://localhost:7002` (el puerto de la sede en `sedes.json`).

Para ver solo la página con datos de ejemplo en memoria, sin archivos de configuración ni RabbitMQ:

```bash
java -jar target/convitec.jar ALA --demo
```

### Las 4 sedes en 2 computadoras

1. Instalar RabbitMQ en la computadora A y crear el usuario `convitec` (el usuario `guest` solo funciona en `localhost`).
   Pasos en [Instalar RabbitMQ](#instalar-rabbitmq).
2. En las dos computadoras, poner en `config/app.json` la IP de la computadora A como `rabbitHost`.
3. Computadora A: `java -jar target/convitec.jar LIB` y `java -jar target/convitec.jar ALA`.
4. Computadora B: `java -jar target/convitec.jar SJO` y `java -jar target/convitec.jar LIM`.
5. Abrir la página de cada sede en `http://<ip-de-la-computadora>:<puerto>`.

## Instalar RabbitMQ

RabbitMQ se instala **solo en una computadora** (la A). Las 4 sedes, estén en la A o en la B, se conectan a ella.

**Windows**

1. Instalar [Erlang/OTP](https://www.erlang.org/downloads) (RabbitMQ lo necesita) y después el instalador de
   [RabbitMQ para Windows](https://www.rabbitmq.com/docs/install-windows). Queda corriendo como servicio.
2. Abrir *RabbitMQ Command Prompt (sbin dir)* como administrador.

**Linux (Ubuntu / Debian)**

```bash
sudo apt install rabbitmq-server
sudo systemctl enable --now rabbitmq-server
```

**macOS**: `brew install rabbitmq` y `brew services start rabbitmq`.

**Crear el usuario `convitec`** (en la misma consola, con `sudo` en Linux):

```bash
rabbitmqctl add_user convitec convitec
rabbitmqctl set_permissions -p / convitec ".*" ".*" ".*"
rabbitmqctl set_user_tags convitec administrator   # opcional: permite entrar a la consola web
```

El usuario y la clave tienen que ser los mismos de `config/app.json` (`rabbitUsuario` y `rabbitClave`).

**Dejar pasar las conexiones de la computadora B**: abrir el puerto TCP **5672** en el firewall de la
computadora A (en Windows: *Firewall de Windows Defender → Reglas de entrada → Nueva regla → Puerto 5672*).
Las dos computadoras deben estar en la misma red; la IP de la A se ve con `ipconfig` (Windows) o `ip addr` (Linux).

**Probar** (opcional): con el plugin de administración (`rabbitmq-plugins enable rabbitmq_management`) se abre
`http://<ip-de-A>:15672` y se entra con `convitec`. Al arrancar las sedes aparecen el exchange `convitec` y
las colas `sede.LIB`, `sede.ALA`, `sede.SJO` y `sede.LIM`.

## Mensajes entre sedes

Todas las sedes publican en el exchange `convitec` de tipo *fanout*, que copia cada mensaje a la cola de
cada sede (`sede.<CODIGO>`). Cada sede lee su cola e ignora los mensajes que ella misma envió, los que son
para otra sede, los que traen JSON roto y los de un tipo desconocido. Las colas son durables: si una sede
está apagada, sus mensajes la esperan y los procesa en orden al arrancar.

Los mensajes son JSON planos, por ejemplo `{ "tipo": "RESERVAR", "de": "ALA", "para": "LIM", "pedidoId": "ALA-1001", "codigo": "P02", "cantidad": 3 }`.

| Tipo | De → para | Qué hace quien lo recibe |
|---|---|---|
| `HOLA` | la sede que arranca → `TODOS` | responde un `STOCK` por producto |
| `STOCK` | la sede dueña → `TODOS` o una sede | actualiza su copia de la existencia de esa sede |
| `RESERVAR` | la sede del pedido → la sede dueña | si alcanza, rebaja y guarda la reserva; responde `RESPUESTA` |
| `RESPUESTA` | la sede dueña → la sede del pedido | `ok: true`, o `ok: false` con el `motivo` |
| `CONFIRMAR` | la sede del pedido → cada sede participante | la reserva queda rebajada |
| `LIBERAR` | la sede del pedido → cada sede participante | devuelve las unidades reservadas |

Reglas:

- **Solo la sede dueña cambia su existencia.** Las demás tienen una copia que solo cambia con `STOCK`.
  Así dos sedes nunca venden la misma unidad: si dos pedidos piden lo último, la sede dueña atiende un
  `RESERVAR` a la vez y al segundo le responde que no.
- Un pedido espera las respuestas como máximo **5 segundos**. Si una sede no contesta (por ejemplo, está
  apagada), el pedido se cancela y se envía `LIBERAR` a todas las participantes.
- `CONFIRMAR` y `LIBERAR` repetidos no hacen nada la segunda vez, y un `RESERVAR` de un pedido que ya se
  cerró se rechaza (pasa cuando la sede apagada arranca y procesa mensajes viejos).

## API REST

Cada sede expone estas rutas en su puerto. Las respuestas son JSON; una entrada inválida responde
HTTP 400 con `{ "error": "..." }`.

| # | Método | Ruta | Descripción |
|---|---|---|---|
| 1 | GET | `/api/sede` | datos de la sede, las cuatro sedes y los destinos posibles |
| 2 | GET | `/api/catalogo` | catálogo global con la existencia en cada sede |
| 3 | GET | `/api/inventario` | inventario local (precio y existencia de esta sede) |
| 4 | POST | `/api/inventario/{codigo}` | agregar unidades: `{ "cantidad": 10 }` |
| 5 | GET | `/api/pedidos` | historial de pedidos (todos los estados) |
| 6 | GET | `/api/pedidos/pendientes` | pedidos que esperan entrega |
| 7 | POST | `/api/pedidos` | nuevo pedido: `{ "destino": "Heredia", "mostrador": false, "items": [{ "codigo": "P01", "cantidad": 2 }] }` |
| 8 | GET | `/api/entregas` | recorridos con sus pasos y tiempo total |
| 9 | POST | `/api/entregas/siguiente` | entrega en el siguiente destino más cercano (Dijkstra) |
| 10 | GET | `/api/ventas` | historial de ventas |
| 11 | GET | `/api/estadisticas` | producto estrella, más vendidos y peores pedidos |

Un pedido que no se puede completar (sin existencias o destino inalcanzable) responde 200 con
`ok: false` y el motivo, porque la solicitud sí era válida.

## Estructura del código

| Paquete | Contenido | Responsable |
|---|---|---|
| `convitec.modelo` | entidades: Producto, Sede, Pedido, Venta, Reserva, Mensaje, Recorrido… | P1 |
| `convitec.estructuras` | ListaEnlazada, Cola, ArbolAVL, Comparador y merge sort propios | P1 |
| `convitec.persistencia` | AlmacenJson (archivos de cada sede) y Config | P1 |
| `convitec.grafo` | grafo con matriz de adyacencia, Dijkstra y planificador | P2 |
| `convitec.mensajeria` | cliente de RabbitMQ | P3 |
| `convitec.servicios` | inventario, pedidos, despacho, reloj y estadísticas | P2, P3 y P4 |
| `convitec.api` | servidor REST y página web (`src/main/resources/public`) | P4 |

## Integración de rutas y despachos

El arranque normal de `App` crea un grafo desde `config/rutas.json` y pasa a P3
`Dijkstra.calcular(grafo, sede.getUbicacion())::alcanzable` para validar pedidos.
La misma matriz alimenta al planificador. Cada selección recalcula las distancias desde
la última entrega. Un empate favorece al primer destino pendiente en la cola.

```java
DespachoService despacho = DespachoService.crear(config, new PlanificadorRutas(grafo),
        new PedidosParaDespacho(pedidos));
RelojVirtual reloj = RelojVirtual.crear(config, despacho);
```

Una instancia por sede. `siguientePaso()` devuelve el paso entregado o `null` si no hay
destinos alcanzables. `despacharTodo()` atiende el lote inicial. Los pedidos nuevos esperan
la siguiente salida. `recorridos()` entrega copias del historial para la API. La venta
existente recibe el tiempo acumulado al entregar. El historial web y las estadísticas
consultan las ventas asociadas a pedidos entregados, incluidas las entregas locales de cero minutos.

El reloj se inicia con `iniciar()` y se detiene con `detener()`. Antes de solicitar la salida
de las 11:00 o 15:00 virtuales, registra el intento en `data/<SEDE>/salidas.json`.
Un arranque tardío, un minuto perdido o una salida que coincide con otro recorrido no genera
un despacho de recuperación. Si el proceso termina entre registrar el intento y despachar,
esa salida queda consumida.

`data/<SEDE>/recorridos.json` se guarda al iniciar una entrega, después de cada paso y al
finalizar. Cada archivo se reemplaza individualmente. Ante un recorrido interrumpido o una
confirmación incierta, consultar `getMotivoBloqueo()`, conservar los archivos y conciliar
los IDs y tiempos con `pedidos.json` y `ventas.json` antes de reiniciar esa sede.
Ante un fallo aislado de escritura del historial en un proceso vivo, `guardarRecorridos()`
permite reintentar sin volver a confirmar pedidos.

## Diagrama UML de clases

GitHub dibuja el diagrama a partir de este bloque Mermaid. Muestra las clases principales de una
sede y cómo se relacionan; los métodos se resumen a los públicos más importantes.

```mermaid
classDiagram
    direction TB

    %% ---------- Modelo ----------
    class Producto {
        -String codigo
        -String nombre
        -String descripcion
        -String categoria
        -double precio
    }
    class Sede {
        -String codigo
        -String nombre
        -String ubicacion
        -int puerto
    }
    class NodoCatalogo {
        -Producto producto
        -int[] existencias
        +getExistencia(int sede) int
        +setExistencia(int sede, int cantidad)
        +getExistenciaTotal() int
    }
    class Pedido {
        -String id
        -String sede
        -String fechaCreacion
        -EstadoPedido estado
        -String destino
        -boolean mostrador
        -LineaPedido[] lineas
        -int tiempoTraslado
        -String motivoCancelacion
        +getTotal() double
        +getSedesParticipantes() String[]
        +cancelar(String motivo)
    }
    class LineaPedido {
        -String codigo
        -String nombre
        -int cantidad
        -double precioUnitario
        -String sedeQueSuministra
    }
    class EstadoPedido {
        <<enumeration>>
        RESERVANDO
        PENDIENTE
        EN_RUTA
        ENTREGADO
        CANCELADO
    }
    class Venta {
        -String pedidoId
        -String fecha
        -String sede
        -String[] sedesParticipantes
        -boolean mostrador
        -int tiempoEntrega
        -LineaPedido[] lineas
        -double montoTotal
    }
    class Reserva {
        -String pedidoId
        -String sedeSolicitante
        -String codigo
        -int cantidad
    }
    class Mensaje {
        -TipoMensaje tipo
        -String de
        -String para
        -String pedidoId
        -String codigo
        -Integer cantidad
        -Boolean ok
        -String motivo
    }
    class TipoMensaje {
        <<enumeration>>
        HOLA
        STOCK
        RESERVAR
        RESPUESTA
        CONFIRMAR
        LIBERAR
    }
    class Recorrido {
        -String sede
        -String horaSalida
        -PasoRecorrido[] pasos
        -int tiempoTotal
        -boolean terminado
    }
    class PasoRecorrido {
        -String desde
        -String hasta
        -String[] camino
        -int minutos
        -int tiempoAcumulado
        -String[] pedidosEntregados
    }
    class ResultadoPedido {
        -boolean ok
        -String mensaje
        -Pedido pedido
    }

    %% ---------- Estructuras propias ----------
    class ListaEnlazada~T~ {
        +agregar(T x)
        +obtener(int i) T
        +eliminar(T x) boolean
        +tamano() int
        +toArray(T[] molde) T[]
    }
    class Cola~T~ {
        +encolar(T x)
        +desencolar() T
        +verFrente() T
        +tamano() int
    }
    class ArbolAVL~V~ {
        +insertar(String clave, V valor)
        +buscar(String clave) V
        +contiene(String clave) boolean
        +enOrden(V[] molde) V[]
    }
    class Comparador~T~ {
        <<interface>>
        +comparar(T a, T b) int
    }
    class Ordenamiento {
        +mergeSort(T[] arreglo, Comparador c)$
    }

    %% ---------- Grafo ----------
    class Grafo {
        -String[] nombres
        -int[][] matriz
        +cargar(String rutaJson)$ Grafo
        +indiceDe(String lugar) int
        +peso(int a, int b) int
    }
    class Dijkstra {
        +calcular(Grafo g, String origen)$ ResultadoDijkstra
    }
    class ResultadoDijkstra {
        -int[] distancias
        -int[] predecesores
        +distancia(String destino) int
        +alcanzable(String destino) boolean
        +camino(String destino) String[]
    }
    class PlanificadorRutas {
        +seleccionar(String actual, String[] pendientes) Seleccion
    }

    %% ---------- Mensajería ----------
    class CanalMensajes {
        <<interface>>
        +enviar(Mensaje m)
        +alRecibir(ManejadorMensajes h)
    }
    class ManejadorMensajes {
        <<interface>>
        +manejar(Mensaje m)
    }
    class ClienteRabbit {
        -String codigoSede
        +conectar(Config config)
        +cerrar()
    }

    %% ---------- Servicios ----------
    class InventarioService {
        +productos() NodoCatalogo[]
        +agregarUnidades(String codigo, int cantidad)
        +existencia(String codigo, int sede) int
        +reservar(...) String
        +confirmar(String pedidoId)
        +liberar(String pedidoId)
        +procesar(Mensaje m)
    }
    class PedidoService {
        +registrar(String destino, boolean mostrador, LineaPedido[] items) ResultadoPedido
        +pedidos() Pedido[]
        +pendientes() Cola~Pedido~
        +ventas() Venta[]
        +marcarEntregado(String id, int minutos) boolean
    }
    class VerificadorRutas {
        <<interface>>
        +esAlcanzable(String destino) boolean
    }
    class EsperaReservas {
        +esperar(long ms) boolean
        +recibir(Mensaje respuesta)
    }
    class DespachoService {
        +siguientePaso() PasoRecorrido
        +despacharTodo()
        +recorridos() Recorrido[]
    }
    class FuentePedidos {
        <<interface>>
    }
    class PedidosParaDespacho
    class RelojVirtual {
        +horaVirtual() String
        +iniciar()
        +detener()
    }
    class EstadisticasService {
        +estrella() Producto
        +masVendidos() Producto[]
        +peoresPedidos() Venta[]
    }
    class FuenteVentas {
        <<interface>>
        +ventas() Venta[]
    }

    %% ---------- Persistencia ----------
    class AlmacenJson {
        +guardar(String archivo, T[] datos)
        +cargar(String archivo, Class tipo) T[]
    }
    class Config {
        +cargar(String carpeta, String sede)$ Config
        +getSedes() Sede[]
        +getProductosIniciales() NodoCatalogo[]
    }

    %% ---------- API y arranque ----------
    class DatosSede {
        <<interface>>
    }
    class DatosReales
    class DatosFalsos
    class ServidorRest {
        +iniciar(int puerto)
        +detener()
    }
    class App {
        +main(String[] args)$
    }

    %% ---------- Relaciones ----------
    NodoCatalogo *-- Producto
    Pedido *-- "1..*" LineaPedido
    Pedido --> EstadoPedido
    Venta *-- "1..*" LineaPedido
    Venta ..> Pedido : se crea a partir de
    ResultadoPedido --> Pedido
    Recorrido *-- "0..*" PasoRecorrido
    Mensaje --> TipoMensaje

    Ordenamiento ..> Comparador

    ClienteRabbit ..|> CanalMensajes
    ClienteRabbit o-- "0..*" ManejadorMensajes
    CanalMensajes ..> Mensaje

    InventarioService *-- ArbolAVL : catálogo por código
    InventarioService *-- ListaEnlazada : reservas
    InventarioService --> CanalMensajes
    InventarioService --> AlmacenJson
    InventarioService --> "4" Sede
    InventarioService ..> Reserva

    PedidoService --> InventarioService
    PedidoService --> CanalMensajes
    PedidoService --> VerificadorRutas
    PedidoService *-- Cola : pendientes
    PedidoService *-- ListaEnlazada : pedidos y ventas
    PedidoService ..> EsperaReservas
    PedidoService --> AlmacenJson

    Dijkstra ..> Grafo
    Dijkstra ..> ResultadoDijkstra
    PlanificadorRutas --> Grafo
    PlanificadorRutas ..> Dijkstra
    VerificadorRutas ..> ResultadoDijkstra : alcanzable()

    DespachoService --> PlanificadorRutas
    DespachoService --> FuentePedidos
    DespachoService *-- ListaEnlazada : historial
    DespachoService ..> Recorrido
    DespachoService --> AlmacenJson
    PedidosParaDespacho ..|> FuentePedidos
    PedidosParaDespacho --> PedidoService
    RelojVirtual --> DespachoService : salidas de 11 h y 15 h

    EstadisticasService --> FuenteVentas
    EstadisticasService ..> Ordenamiento : mergeSort

    DatosReales ..|> DatosSede
    DatosFalsos ..|> DatosSede
    DatosReales --> InventarioService
    DatosReales --> PedidoService
    DatosReales --> DespachoService
    DatosReales --> RelojVirtual
    ServidorRest --> DatosSede
    ServidorRest --> EstadisticasService

    App ..> Config
    App ..> ClienteRabbit
    App ..> ServidorRest
    App ..> DatosReales
```

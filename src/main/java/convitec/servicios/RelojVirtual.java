package convitec.servicios;

import convitec.persistencia.AlmacenJson;
import convitec.persistencia.Config;

import java.time.Clock;
import java.util.function.LongSupplier;

/**
 * Un segundo real representa un minuto virtual: segundoEpoch % 1440.
 * Intenta las salidas de 11:00 y 15:00 solo al observar esos minutos exactos.
 * La fábrica crear() conserva la última salida intentada en la carpeta de la sede.
 * Usar una instancia por sede, con el mismo DespachoService que usa el despacho manual.
 */
public class RelojVirtual {

    /** Sustituible en pruebas para controlar el hilo sin esperar tiempo real. */
    @FunctionalInterface
    interface Pausa {
        void esperar() throws InterruptedException;
    }

    private static final int MINUTOS_POR_DIA = 1440;
    private static final int SALIDA_MANANA = 11 * 60;
    private static final int SALIDA_TARDE = 15 * 60;
    private static final String ARCHIVO_SALIDAS = "salidas.json";
    private static final Pausa PAUSA_PERIODICA = () -> Thread.sleep(100);

    private final Runnable despachar;
    private final LongSupplier segundosEpoch;
    private final Pausa pausa;
    private final AlmacenJson almacen;
    private final Object candado = new Object();

    private Thread hilo;
    private volatile boolean detencionSolicitada;
    private boolean comprobando;
    private long diaControlado = Long.MIN_VALUE;
    private long ultimaSalida = Long.MIN_VALUE;

    public RelojVirtual(DespachoService despacho) {
        this(despacho, Clock.systemUTC());
    }

    /** Permite cambiar la lectura del tiempo sin cambiar la lógica de horarios. */
    public RelojVirtual(DespachoService despacho, Clock relojReal) {
        this(accionDe(despacho), segundosDe(relojReal), PAUSA_PERIODICA);
    }

    /** Reloj de producción. Reutiliza la carpeta de P1 para conservar los intentos al reiniciar. */
    public static RelojVirtual crear(Config config, DespachoService despacho) {
        if (config == null) {
            throw new IllegalArgumentException("Se necesita la configuración de la sede");
        }
        return new RelojVirtual(accionDe(despacho), segundosDe(Clock.systemUTC()), PAUSA_PERIODICA,
                new AlmacenJson(config.getCarpetaDatosSede()));
    }

    /** Constructor de prueba: acción, tiempo y pausa independientes, sin crear servicios falsos globales. */
    RelojVirtual(Runnable despachar, LongSupplier segundosEpoch, Pausa pausa) {
        this(despachar, segundosEpoch, pausa, null);
    }

    RelojVirtual(Runnable despachar, LongSupplier segundosEpoch, Pausa pausa, AlmacenJson almacen) {
        if (despachar == null || segundosEpoch == null || pausa == null) {
            throw new IllegalArgumentException("El reloj necesita despacho, fuente de tiempo y pausa");
        }
        this.despachar = despachar;
        this.segundosEpoch = segundosEpoch;
        this.pausa = pausa;
        this.almacen = almacen;
        if (almacen != null) {
            Long[] salidas = almacen.cargarEstricto(ARCHIVO_SALIDAS, Long[].class);
            if (salidas.length == 0 && !almacen.existe(ARCHIVO_SALIDAS)) {
                return;
            }
            if (salidas.length != 1 || salidas[0] == null || !esSalida(salidas[0])) {
                throw new IllegalStateException("Marca de salida inválida en " + ARCHIVO_SALIDAS);
            }
            ultimaSalida = salidas[0];
            diaControlado = Math.floorDiv(ultimaSalida, MINUTOS_POR_DIA);
        }
    }

    /** Minuto entre 0 y 1439; floorMod también define el comportamiento antes del epoch. */
    public int minutoVirtual() {
        return (int) Math.floorMod(segundosEpoch.getAsLong(), MINUTOS_POR_DIA);
    }

    /** Día virtual absoluto: división entera de los segundos epoch entre 1440. */
    public long diaVirtual() {
        return Math.floorDiv(segundosEpoch.getAsLong(), MINUTOS_POR_DIA);
    }

    /** Hora virtual HH:mm, independiente de la zona horaria real de la computadora. */
    public String horaVirtual() {
        int minuto = minutoVirtual();
        return dosDigitos(minuto / 60) + ":" + dosDigitos(minuto % 60);
    }

    /**
     * Comprueba una muestra del tiempo; también puede llamarse sin iniciar el hilo.
     * Cada horario se marca antes de invocar el despacho, como máximo una vez por día.
     * Si DespachoService ya tiene un recorrido activo, su método ignora la salida:
     * esta se considera intentada y no se reprograma. Lo mismo ocurre ante una excepción.
     * No hay recuperación si se inicia tarde o se salta el minuto exacto.
     * Un retroceso del reloj no vuelve a habilitar horarios anteriores a la última salida.
     * En modo persistente se registra el segundo epoch antes de llamar a DespachoService.
     * Si falla el guardado se omite la salida. Si el proceso se cierra después de guardar,
     * la salida queda intentada aunque la entrega aún no se haya iniciado.
     * Las excepciones se propagan al llamador; el hilo periódico las registra y continúa.
     */
    public void comprobar() {
        synchronized (candado) {
            if (comprobando) {
                return;
            }
            comprobando = true;
        }
        try {
            long segundos = segundosEpoch.getAsLong();
            long dia = Math.floorDiv(segundos, MINUTOS_POR_DIA);
            if (dia < diaControlado) {
                return;
            }
            diaControlado = dia;
            if (segundos <= ultimaSalida || !esSalida(segundos)) {
                return;
            }
            // Solo un comprobador puede llegar aquí. No retenemos el candado durante la E/S.
            ultimaSalida = segundos;
            if (almacen != null) {
                almacen.guardar(ARCHIVO_SALIDAS, new Long[]{segundos});
            }
            despachar.run();
        } finally {
            synchronized (candado) {
                comprobando = false;
            }
        }
    }

    /** Inicia un único hilo daemon; las llamadas repetidas mientras exista ese hilo no hacen nada. */
    public void iniciar() {
        synchronized (candado) {
            if (hilo != null) {
                return;
            }
            Thread nuevo = new Thread(this::ejecutar, "convitec-reloj-virtual");
            nuevo.setDaemon(true);
            detencionSolicitada = false;
            hilo = nuevo;
            try {
                nuevo.start();
            } catch (RuntimeException | Error e) {
                hilo = null;
                throw e;
            }
        }
    }

    /**
     * Solicita interrupción y espera como máximo un segundo por el cierre.
     * Si una operación externa ignora la interrupción, estaActivo() continúa en true
     * y no se permite crear otro hilo hasta que termine el anterior.
     * Conserva las marcas de horarios al detener e iniciar esta misma instancia.
     */
    public void detener() {
        Thread actual;
        synchronized (candado) {
            actual = hilo;
            if (actual == null) {
                return;
            }
            // Una operación externa puede consumir la interrupción antes de devolver el control.
            detencionSolicitada = true;
            actual.interrupt();
        }
        if (actual == Thread.currentThread()) {
            return;
        }
        try {
            actual.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Indica si el hilo todavía existe, incluido el proceso de detención. */
    public boolean estaActivo() {
        synchronized (candado) {
            return hilo != null;
        }
    }

    private void ejecutar() {
        try {
            while (!debeDetenerse()) {
                try {
                    comprobar();
                } catch (RuntimeException e) {
                    System.err.println("Aviso: falló la comprobación del reloj virtual: " + e.getMessage());
                }
                if (debeDetenerse()) {
                    break;
                }
                pausa.esperar();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (candado) {
                if (hilo == Thread.currentThread()) {
                    hilo = null;
                }
            }
        }
    }

    private boolean debeDetenerse() {
        return detencionSolicitada || Thread.currentThread().isInterrupted();
    }

    private static boolean esSalida(long segundos) {
        int minuto = Math.floorMod(segundos, MINUTOS_POR_DIA);
        return minuto == SALIDA_MANANA || minuto == SALIDA_TARDE;
    }

    private static Runnable accionDe(DespachoService despacho) {
        if (despacho == null) {
            throw new IllegalArgumentException("El servicio de despachos no puede ser null");
        }
        return despacho::despacharTodo;
    }

    private static LongSupplier segundosDe(Clock relojReal) {
        if (relojReal == null) {
            throw new IllegalArgumentException("La fuente de tiempo no puede ser null");
        }
        return () -> relojReal.instant().getEpochSecond();
    }

    private static String dosDigitos(int valor) {
        return valor < 10 ? "0" + valor : Integer.toString(valor);
    }
}

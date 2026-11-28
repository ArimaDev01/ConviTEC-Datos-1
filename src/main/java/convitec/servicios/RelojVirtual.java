package convitec.servicios;

import java.time.Clock;
import java.util.function.LongSupplier;

/**
 * Un segundo real representa un minuto virtual: segundoEpoch % 1440.
 * Intenta las salidas de 11:00 y 15:00 solo al observar esos minutos exactos.
 * No recupera salidas pasadas ni persiste las marcas al reiniciar la aplicación.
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

    private final Runnable despachar;
    private final LongSupplier segundosEpoch;
    private final Pausa pausa;
    private final Object candado = new Object();

    private Thread hilo;
    private boolean comprobando;
    private long diaControlado = Long.MIN_VALUE;
    private boolean mananaIntentada;
    private boolean tardeIntentada;

    public RelojVirtual(DespachoService despacho) {
        this(despacho, Clock.systemUTC());
    }

    /** Permite cambiar la lectura del tiempo sin cambiar la lógica de horarios. */
    public RelojVirtual(DespachoService despacho, Clock relojReal) {
        this(accionDe(despacho), segundosDe(relojReal), () -> Thread.sleep(100));
    }

    /** Constructor de prueba: acción, tiempo y pausa independientes, sin crear servicios falsos globales. */
    RelojVirtual(Runnable despachar, LongSupplier segundosEpoch, Pausa pausa) {
        if (despachar == null || segundosEpoch == null || pausa == null) {
            throw new IllegalArgumentException("El reloj necesita despacho, fuente de tiempo y pausa");
        }
        this.despachar = despachar;
        this.segundosEpoch = segundosEpoch;
        this.pausa = pausa;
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
     * Un retroceso del reloj no vuelve a habilitar horarios de días ya observados.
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
            int minuto = (int) Math.floorMod(segundos, MINUTOS_POR_DIA);
            boolean corresponde = false;
            synchronized (candado) {
                if (dia < diaControlado) {
                    return;
                }
                if (dia > diaControlado) {
                    diaControlado = dia;
                    mananaIntentada = false;
                    tardeIntentada = false;
                }
                if (minuto == SALIDA_MANANA && !mananaIntentada) {
                    mananaIntentada = true;
                    corresponde = true;
                } else if (minuto == SALIDA_TARDE && !tardeIntentada) {
                    tardeIntentada = true;
                    corresponde = true;
                }
            }
            // No mantenemos el candado del reloj durante una entrega o una escritura de P3.
            if (corresponde) {
                despachar.run();
            }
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
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    comprobar();
                } catch (RuntimeException e) {
                    System.err.println("Aviso: falló la comprobación del reloj virtual: " + e.getMessage());
                }
                if (Thread.currentThread().isInterrupted()) {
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

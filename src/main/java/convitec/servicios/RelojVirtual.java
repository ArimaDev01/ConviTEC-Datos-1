package convitec.servicios;

import java.util.function.LongSupplier;

/**
 * Reloj de la sede: 1 segundo real = 1 minuto virtual, así un día virtual dura 24 minutos.
 * Un hilo revisa la hora cada 100 ms y despacha a las 11:00 y a las 15:00 virtuales.
 */
public class RelojVirtual {
    private static final int MINUTOS_POR_DIA = 1440;
    private static final int SALIDA_MANANA = 11 * 60;
    private static final int SALIDA_TARDE = 15 * 60;

    private final Runnable despachar;
    private final LongSupplier segundos;
    private long ultimaSalida = -1;
    private Thread hilo;

    public RelojVirtual(DespachoService despacho) {
        this(despacho::despacharTodo, () -> System.currentTimeMillis() / 1000);
    }

    /** Para pruebas: qué hacer al despachar y de dónde sale la hora. */
    public RelojVirtual(Runnable despachar, LongSupplier segundos) {
        this.despachar = despachar;
        this.segundos = segundos;
    }

    /** Minuto del día virtual, de 0 a 1439. */
    public int minutoVirtual() {
        return (int) Math.floorMod(segundos.getAsLong(), MINUTOS_POR_DIA);
    }

    /** Hora virtual como HH:mm. */
    public String horaVirtual() {
        int minuto = minutoVirtual();
        return String.format("%02d:%02d", minuto / 60, minuto % 60);
    }

    /** Despacha si es hora de salida; una sola vez por salida aunque se revise varias veces en ese minuto. */
    synchronized void comprobar() {
        long ahora = segundos.getAsLong();
        int minuto = (int) Math.floorMod(ahora, MINUTOS_POR_DIA);
        if ((minuto == SALIDA_MANANA || minuto == SALIDA_TARDE) && ahora != ultimaSalida) {
            ultimaSalida = ahora;
            despachar.run();
        }
    }

    public synchronized void iniciar() {
        if (hilo != null) {
            return;
        }
        hilo = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    comprobar();
                } catch (RuntimeException e) {
                    System.err.println("Aviso: falló el despacho automático: " + e.getMessage());
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "convitec-reloj");
        hilo.setDaemon(true);
        hilo.start();
    }

    public synchronized void detener() {
        if (hilo != null) {
            hilo.interrupt();
            hilo = null;
        }
    }
}

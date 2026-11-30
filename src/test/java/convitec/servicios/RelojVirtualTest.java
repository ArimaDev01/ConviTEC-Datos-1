package convitec.servicios;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RelojVirtualTest {
    private static final long ONCE = 11 * 60;
    private static final long QUINCE = 15 * 60;

    private long ahora;
    private int despachos;
    private final RelojVirtual reloj = new RelojVirtual(() -> despachos++, () -> ahora);

    @Test
    void cadaSegundoRealEsUnMinutoVirtual() {
        ahora = 0;
        assertEquals("00:00", reloj.horaVirtual());
        ahora = 659;
        assertEquals("10:59", reloj.horaVirtual());
        ahora = 1440 + QUINCE + 7; // el día siguiente
        assertEquals("15:07", reloj.horaVirtual());
    }

    @Test
    void despachaALas11YALas15UnaSolaVezPorSalida() {
        ahora = ONCE;
        reloj.comprobar();
        reloj.comprobar(); // el hilo revisa varias veces en el mismo segundo
        assertEquals(1, despachos);
        ahora = QUINCE;
        reloj.comprobar();
        assertEquals(2, despachos);
        ahora = 1440 + ONCE; // otro día virtual
        reloj.comprobar();
        assertEquals(3, despachos);
    }

    @Test
    void noDespachaEnOtrasHoras() {
        for (ahora = 0; ahora < 1440; ahora++) {
            if (ahora != ONCE && ahora != QUINCE) {
                reloj.comprobar();
            }
        }
        assertEquals(0, despachos);
    }

    @Test
    void elHiloDespachaSolo() throws Exception {
        ahora = ONCE;
        reloj.iniciar();
        Thread.sleep(300);
        reloj.detener();
        assertEquals(1, despachos);
    }
}

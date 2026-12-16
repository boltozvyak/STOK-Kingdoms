package ru.stok.kingdoms.core;

import org.junit.jupiter.api.Test;

final class CoreRegressionTest {
    @Test void mill() throws Exception { Mill.main(new String[]{"test"}); }
    @Test void production() throws Exception { Production.main(new String[]{"test"}); }
    @Test void relocation() throws Exception { Relocation.main(new String[]{"test"}); }
    @Test void settlement() throws Exception { Settlement.main(new String[]{"test"}); }
    @Test void supply() throws Exception { Supply.main(new String[]{"test"}); }
    @Test void warehouse() throws Exception { Warehouse.main(new String[]{"test"}); }
    @Test void duplicateShift() throws Exception { StokShiftCheck.main(new String[0]); }
}

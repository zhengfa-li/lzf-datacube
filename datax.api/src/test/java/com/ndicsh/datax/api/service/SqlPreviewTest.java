package com.ndicsh.datax.api.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;
import java.sql.Types;

import static org.assertj.core.api.Assertions.assertThat;

class SqlPreviewTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 100, 101, 150})
    void capsRowsWithoutLosingNullsOrDuplicateLabels(int count) throws Exception {
        RowSetMetaDataImpl meta = new RowSetMetaDataImpl();
        meta.setColumnCount(2);
        for (int i = 1; i <= 2; i++) {
            meta.setColumnType(i, Types.VARCHAR);
            meta.setColumnTypeName(i, "varchar");
            meta.setColumnLabel(i, "label");
            meta.setColumnName(i, "label");
        }
        try (CachedRowSet data = RowSetProvider.newFactory().createCachedRowSet()) {
            data.setMetaData(meta);
            for (int i = 0; i < count; i++) {
                data.moveToInsertRow();
                data.updateNull(1);
                data.updateString(2, "field");
                data.insertRow();
                data.moveToCurrentRow();
            }
            data.beforeFirst();
            var preview = MetadataService.readPreview(data, System.nanoTime());
            assertThat(preview.columns()).extracting(MetadataService.Column::name).containsExactly("label", "label");
            assertThat(preview.rows()).hasSize(Math.min(count, 100));
            assertThat(preview.truncated()).isEqualTo(count > 100);
            assertThat(preview.elapsedMs()).isGreaterThanOrEqualTo(0);
            if (count > 0) {
                assertThat(preview.rows().get(0)).containsExactly(null, "field");
            }
        }
    }
}

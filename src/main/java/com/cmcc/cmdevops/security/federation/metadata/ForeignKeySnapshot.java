package com.cmcc.cmdevops.security.federation.metadata;

import java.util.ArrayList;
import java.util.List;

/** 已采集表上的外键。父表不在本次映射范围内时，直接映射不生成对象属性。 */
public class ForeignKeySnapshot {

    private List<String> columns = new ArrayList<>();
    private String refCatalog;
    private String refSchema;
    private String refTable;
    private List<String> refColumns = new ArrayList<>();

    public List<String> getColumns() {
        return columns;
    }

    public void setColumns(List<String> columns) {
        this.columns = columns == null ? new ArrayList<>() : columns;
    }

    public String getRefCatalog() {
        return refCatalog;
    }

    public void setRefCatalog(String refCatalog) {
        this.refCatalog = refCatalog;
    }

    public String getRefSchema() {
        return refSchema;
    }

    public void setRefSchema(String refSchema) {
        this.refSchema = refSchema;
    }

    public String getRefTable() {
        return refTable;
    }

    public void setRefTable(String refTable) {
        this.refTable = refTable;
    }

    public List<String> getRefColumns() {
        return refColumns;
    }

    public void setRefColumns(List<String> refColumns) {
        this.refColumns = refColumns == null ? new ArrayList<>() : refColumns;
    }
}

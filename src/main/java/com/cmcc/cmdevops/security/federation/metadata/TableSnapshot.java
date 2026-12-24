package com.cmcc.cmdevops.security.federation.metadata;

import java.util.ArrayList;
import java.util.List;

public class TableSnapshot {

    private String catalog;
    private String schema;
    private String table;
    private String comment;
    private String collectedAt;
    private List<ColumnSnapshot> columns = new ArrayList<>();
    private List<String> primaryKey = new ArrayList<>();
    private List<ForeignKeySnapshot> foreignKeys = new ArrayList<>();

    public String getCatalog() {
        return catalog;
    }

    public void setCatalog(String catalog) {
        this.catalog = catalog;
    }

    public String getSchema() {
        return schema;
    }

    public void setSchema(String schema) {
        this.schema = schema;
    }

    public String getTable() {
        return table;
    }

    public void setTable(String table) {
        this.table = table;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public String getCollectedAt() {
        return collectedAt;
    }

    public void setCollectedAt(String collectedAt) {
        this.collectedAt = collectedAt;
    }

    public List<ColumnSnapshot> getColumns() {
        return columns;
    }

    public void setColumns(List<ColumnSnapshot> columns) {
        this.columns = columns == null ? new ArrayList<>() : columns;
    }

    public List<String> getPrimaryKey() {
        return primaryKey;
    }

    public void setPrimaryKey(List<String> primaryKey) {
        this.primaryKey = primaryKey == null ? new ArrayList<>() : primaryKey;
    }

    public List<ForeignKeySnapshot> getForeignKeys() {
        return foreignKeys;
    }

    public void setForeignKeys(List<ForeignKeySnapshot> foreignKeys) {
        this.foreignKeys = foreignKeys == null ? new ArrayList<>() : foreignKeys;
    }

    public String key() {
        return catalog + "." + schema + "." + table;
    }
}

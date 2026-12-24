package com.cmcc.cmdevops.security.federation.metadata;

public class ColumnSnapshot {

    private String name;
    private String type;
    private String comment;

    public ColumnSnapshot() {
    }

    public ColumnSnapshot(String name, String type) {
        this.name = name;
        this.type = type;
    }

    public ColumnSnapshot(String name, String type, String comment) {
        this.name = name;
        this.type = type;
        this.comment = comment;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }
}

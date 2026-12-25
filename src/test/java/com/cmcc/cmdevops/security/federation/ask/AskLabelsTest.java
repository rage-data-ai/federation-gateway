package com.cmcc.cmdevops.security.federation.ask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;

class AskLabelsTest {

    @Test
    void unlabeledTableNamesBecomeChineseBusinessNames() {
        Concept deptType = new Concept(
                "mysql81/tsoc/dept_type", null, null, List.of(), null, null, "mysql81.tsoc.dept_type", null, false);
        Attribute name = new Attribute(
                "mysql81/tsoc/dept_type#log_object_name",
                "数据对象名称",
                null,
                List.of(),
                null,
                deptType.iri(),
                "string",
                "log_object_name",
                null,
                false,
                null);
        Attribute created = new Attribute(
                "mysql81/tsoc/dept_type#createtime",
                "创建时间",
                null,
                List.of(),
                null,
                deptType.iri(),
                "dateTime",
                "createtime",
                null,
                false,
                null);
        assertEquals("数据对象", AskLabels.concept(deptType, List.of(created, name)));
        Concept logField = new Concept(
                "mysql81/tsoc/log_field", null, null, List.of(), null, null, "mysql81.tsoc.log_field", null, false);
        Attribute fieldCreated = new Attribute(
                "mysql81/tsoc/log_field#createtime",
                "创建时间",
                null,
                List.of(),
                null,
                logField.iri(),
                "dateTime",
                "createtime",
                null,
                false,
                null);
        assertNull(AskLabels.concept(logField, List.of(fieldCreated)));
        assertEquals("规则变更记录表", AskLabels.clean("Parser规则变更记录表"));
        assertNull(AskLabels.clean("dept_type"));
        assertEquals("业务对象", AskLabels.displayOrFallback(null, "mysql81/tsoc/dept_type"));
    }
}

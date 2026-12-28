package com.cmcc.cmdevops.security.federation.ask.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.ask.OntologyTools;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.BusinessContext;
import com.cmcc.cmdevops.security.federation.ask.OntologyTools.ConceptView;
import com.cmcc.cmdevops.security.federation.ask.SqlGuard;
import com.cmcc.cmdevops.security.federation.ask.runtime.AskAlignmentReview.Status;
import com.cmcc.cmdevops.security.federation.engine.QueryExecutor;
import com.cmcc.cmdevops.security.federation.llm.LlmClient;
import com.cmcc.cmdevops.security.federation.model.TableRef;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Attribute;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Concept;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Relation;
import com.cmcc.cmdevops.security.federation.ontology.OntologyModel.Snapshot;
import com.cmcc.cmdevops.security.federation.ontology.OntologyRepository;
import com.cmcc.cmdevops.security.federation.security.CatalogAclService;
import com.cmcc.cmdevops.security.federation.security.GatewayRole;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;

import tools.jackson.databind.ObjectMapper;

class AskAlignmentReviewTest {
    private static final String QUESTION = "列出业务区域";
    private static final String TABLE = "mysql.shop.customers";
    private static final String RESTRICTED = "mysql.shop.internal_profile";
    private static final GatewayUser USER = new GatewayUser("analyst", Set.of(GatewayRole.QUERY));
    private static final String SQL = "SELECT DISTINCT district FROM " + TABLE;
    private final OntologyRepository repository = mock(OntologyRepository.class);
    private final OntologyTools ontology = mock(OntologyTools.class);
    private final CatalogAclService acl = mock(CatalogAclService.class);
    private final LlmClient llm = mock(LlmClient.class);
    private final QueryExecutor executor = mock(QueryExecutor.class);
    private final ObjectMapper json = new ObjectMapper();
    private final AskAlignmentReview review = new AskAlignmentReview(repository, ontology, acl, new SqlGuard(executor), llm, json);

    @BeforeEach
    void setup() {
        var customer = new Concept("Customer", "顾客", null, List.of(), null, null, TABLE, null, false);
        var restricted = new Concept("Secret", "私有档案", null, List.of(), null, null, RESTRICTED, null, false);
        var field = new Attribute("district", "地区", null, List.of("营业区"), "业务区域的字典编码",
                customer.iri(), "string", "district", null, false, null);
        var relation = new Relation("profile", "私有关系", null, List.of(), null, customer.iri(), restricted.iri(),
                "id", "customer_id", null, false, false);
        when(repository.snapshot()).thenReturn(new Snapshot(List.of(customer, restricted), List.of(field), List.of(relation),
                List.of(), List.of()));
        when(acl.allowsTable(any())).thenAnswer(call -> {
            assertEquals(USER, GatewayUser.current());
            return TABLE.equals(call.<TableRef>getArgument(0).qualifiedName());
        });
        var concept = new ConceptView("Customer", "顾客", List.of(), null, null, List.of(), TABLE, null, false,
                true, List.of(), List.of(), List.of());
        when(ontology.contextOf(Set.of("Customer"))).thenReturn(new BusinessContext(OntologyTools.STATUS_OK,
                0.8, List.of(), List.of(concept), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of()));
        when(llm.status()).thenReturn(Map.of("configured", true));
    }

    @Test
    void usesMappedFieldEvidenceRespectsCallerAndOnlyExplainsSql() {
        when(llm.complete(anyString(), anyString())).thenAnswer(call -> {
            String evidence = call.getArgument(1);
            assertTrue(evidence.contains("业务区域的字典编码"));
            assertTrue(evidence.contains("district"));
            assertFalse(evidence.contains(RESTRICTED));
            assertFalse(evidence.contains("私有关系"));
            return proposal("Customer", SQL + ";");
        });
        var previous = GatewayUser.current();
        var result = review.review(QUESTION, USER);
        assertEquals(previous, GatewayUser.current());
        assertEquals(Status.MATCHED, result.status());
        assertEquals(SQL, result.sql());
        verify(executor).execute("EXPLAIN (TYPE VALIDATE) " + SQL, 1);
    }

    @Test
    void validatesDatabaseColumnsAndDoesNotTreatFailureAsNoMatch() {
        String invalidColumn = "SELECT missing_column FROM " + TABLE;
        when(llm.complete(anyString(), anyString())).thenReturn(proposal("Customer", invalidColumn));
        when(executor.execute("EXPLAIN (TYPE VALIDATE) " + invalidColumn, 1))
                .thenThrow(new IllegalArgumentException("column not found"));
        assertEquals(Status.UNVERIFIED, review.review(QUESTION, USER).status());
    }

    @Test
    void rejectsUnknownOrUnauthorizedEntitiesAndSqlOutsideSelectedTables() {
        when(llm.complete(anyString(), anyString())).thenReturn(
                proposal("Unknown", SQL), proposal("Secret", SQL),
                proposal("Customer", "SELECT id FROM " + RESTRICTED),
                proposal("Customer", "SELECT 1"),
                proposal("Customer", "DELETE FROM " + TABLE));
        for (int i = 0; i < 5; i++) {
            assertEquals(Status.UNVERIFIED, review.review(QUESTION, USER).status());
        }
        verifyNoInteractions(executor);
    }

    @Test
    void distinguishesAbstentionFromModelErrorsAndMissingConfiguration() {
        when(llm.complete(anyString(), anyString())).thenReturn("{\"concepts\":[],\"sql\":null}", "not JSON")
                .thenThrow(new IllegalStateException());
        assertEquals(Status.NO_CANDIDATE, review.review(QUESTION, USER).status());
        assertEquals(Status.UNAVAILABLE, review.review(QUESTION, USER).status());
        assertEquals(Status.UNAVAILABLE, review.review(QUESTION, USER).status());
        when(llm.status()).thenReturn(Map.of("configured", false));
        assertEquals(Status.UNAVAILABLE, review.review(QUESTION, USER).status());
        verifyNoInteractions(executor);
    }

    private String proposal(String concept, String sql) {
        return json.writeValueAsString(Map.of("concepts", List.of(concept), "sql", sql));
    }
}

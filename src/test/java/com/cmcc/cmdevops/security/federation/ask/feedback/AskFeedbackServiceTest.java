package com.cmcc.cmdevops.security.federation.ask.feedback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.cmcc.cmdevops.security.federation.security.GatewayRole;
import com.cmcc.cmdevops.security.federation.security.GatewayUser;

class AskFeedbackServiceTest {

    @AfterEach
    void clearUser() {
        GatewayUser.clear();
    }

    @Test
    void deleteAllConversationsOnlyRemovesCurrentUserHistory() {
        MemoryAskFeedbackStore store = new MemoryAskFeedbackStore();
        store.saveRun(run("r1", "c1", "yangyi", "解析器组信息有多少"));
        store.saveRun(run("r2", "c2", "yangyi", "规则名称有哪些"));
        store.saveRun(run("r3", "c3", "other", "别人的问题"));
        AskFeedbackService service = new AskFeedbackService(store, () -> 1L);
        GatewayUser.set(new GatewayUser("yangyi", Set.of(GatewayRole.QUERY)));

        assertEquals(2, service.deleteAllConversations());
        assertTrue(service.conversations(null).isEmpty());
        assertTrue(store.findRun("r1").isEmpty());
        assertTrue(store.findRun("r3").isPresent());
        assertEquals(0, service.deleteAllConversations());
    }

    private static AskRun run(String id, String conversationId, String user, String question) {
        return new AskRun(
                id, conversationId, user, null, question, List.of(), AskRun.ANSWERED,
                "ok", null, Map.of(), null, 1L, 1L);
    }
}

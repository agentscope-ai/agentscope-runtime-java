/*
 * Copyright 2025 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.runtime.engine.services.memory.persistence.session;

import java.util.List;
import java.util.Map;

import com.aliyun.openservices.tablestore.agent.memory.MemoryStoreImpl;
import com.aliyun.openservices.tablestore.agent.model.Message;
import com.aliyun.openservices.tablestore.agent.model.Metadata;
import io.agentscope.runtime.engine.schemas.MessageType;
import io.agentscope.runtime.engine.schemas.Role;
import io.agentscope.runtime.engine.schemas.Session;
import io.agentscope.runtime.engine.schemas.TextContent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TableStoreSessionHistoryServiceTest {

    private final MemoryStoreImpl store = mock(MemoryStoreImpl.class);
    private final TableStoreSessionHistoryService history = new TableStoreSessionHistoryService(null);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(history, "memoryStore", store);
        when(store.getSession("user", "session"))
                .thenReturn(new com.aliyun.openservices.tablestore.agent.model.Session("user", "session"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {Role.USER, Role.ASSISTANT, Role.SYSTEM, Role.TOOL})
    void preservesRoleAcrossAppendAndReload(String role) {
        var input = new io.agentscope.runtime.engine.schemas.Message(MessageType.MESSAGE, role);
        input.setContent(List.of(new TextContent("hello")));
        input.setMetadata(Map.of("role", "application metadata"));

        history.appendMessage(new Session("session", "user"), List.of(input)).join();
        ArgumentCaptor<Message> saved = ArgumentCaptor.forClass(Message.class);
        verify(store).putMessage(saved.capture());
        if (role == null) {
            assertFalse(saved.getValue().getMetadata().containsKey("message_role"));
        }
        when(store.listMessages("session")).thenReturn(List.of(saved.getValue()).iterator());

        var restored = history.getSession("user", "session").join().orElseThrow().getMessages().get(0);
        assertEquals(role, restored.getRole());
        assertEquals("application metadata", restored.getMetadata().get("role"));
        assertEquals("hello", ((TextContent) restored.getContent().get(0)).getText());
    }

    @Test
    void readsLegacyMessageWithoutAssumingARole() {
        Message legacy = new Message("session", "id");
        Metadata metadata = new Metadata();
        metadata.put("message_type", MessageType.MESSAGE);
        legacy.setMetadata(metadata);
        legacy.setContent("legacy");
        when(store.listMessages("session")).thenReturn(List.of(legacy).iterator());

        var restored = history.getSession("user", "session").join().orElseThrow().getMessages().get(0);
        assertNull(restored.getRole());
        assertEquals("legacy", ((TextContent) restored.getContent().get(0)).getText());
    }
}

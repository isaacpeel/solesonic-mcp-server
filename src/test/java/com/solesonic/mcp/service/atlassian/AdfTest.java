package com.solesonic.mcp.service.atlassian;

import com.solesonic.model.atlassian.jira.Description;
import com.solesonic.service.atlassian.Adf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdfTest {

    @Test
    void paragraphsAndBullets_roundTrip() {
        String text = "As a user,\nI want a warning\n\nAcceptance criteria:\n\n- Warns at 5 minutes\n- Extends on click";

        Description document = Adf.fromText(text);

        assertEquals("doc", document.type());
        assertEquals(3, document.content().size());
        assertEquals("bulletList", document.content().get(2).type());
        assertEquals(text, Adf.toText(document));
    }

    @Test
    void emptyText_isAnEmptyDocument() {
        assertEquals("", Adf.toText(Adf.fromText("  ")));
    }
}

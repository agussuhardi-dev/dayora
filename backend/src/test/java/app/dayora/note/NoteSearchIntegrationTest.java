package app.dayora.note;

import static org.junit.jupiter.api.Assertions.*;

import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.workspace.WorkspaceService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "DAYORA_POSTGRES_TEST", matches = "true")
class NoteSearchIntegrationTest {
  @Autowired AccountService accounts;
  @Autowired WorkspaceService workspaces;
  @Autowired NoteService notes;

  @Test
  void fullTextSearchRespectsWorkspaceAndPreservesExplicitMarkdown() {
    UUID owner = owner(), other = owner();
    UUID workspace = workspaces.personal(owner), second = workspaces.create(owner,"Second").id();
    var draft = notes.create(owner,"Rencana pekan","**Catatan penting**",workspace,Note.BodyFormat.MARKDOWN);
    notes.create(owner,"Rencana cadangan","Catatan lain",second);
    notes.create(other,"Rencana rahasia","Catatan penting",null);
    assertEquals(List.of(draft.id()), notes.search(owner,workspace,"CATATAN rencana").stream().map(Note::id).toList());
    assertEquals(2,notes.search(owner,null,"rencana").size());
    assertThrows(IllegalArgumentException.class, () -> notes.search(other,workspace,"catatan"));
    assertEquals(Note.BodyFormat.PLAIN_TEXT, notes.list(owner,second).getFirst().bodyFormat());

    var updated = notes.update(owner,draft.id(),draft.revision(),"Rencana pekan","_Dipindahkan_");
    assertEquals(Note.BodyFormat.MARKDOWN,updated.bodyFormat());
    assertTrue(notes.search(owner,workspace,"penting").isEmpty());
    assertEquals(updated.id(),notes.search(owner,workspace,"dipindahkan").getFirst().id());
    notes.delete(owner,updated.id(),updated.revision());
    assertTrue(notes.search(owner,workspace,"dipindahkan").isEmpty());
  }

  private UUID owner() {
    return accounts.create("note-" + UUID.randomUUID(),"integration-password","UTC",Account.Role.USER).id();
  }
}

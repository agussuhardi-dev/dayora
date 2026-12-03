package app.dayora.note;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NoteTest {
  @Test void validatesTitleBodyAndRevision() {
    var id=UUID.randomUUID(); var now=Instant.now();
    assertDoesNotThrow(()->new Note(id,id,id,"Title","",1,now,now,null));
    assertThrows(IllegalArgumentException.class,()->new Note(id,id,id," ","body",1,now,now,null));
    assertThrows(IllegalArgumentException.class,()->new Note(id,id,id,"Title",null,1,now,now,null));
    assertThrows(IllegalArgumentException.class,()->new Note(id,id,id,"Title","body",0,now,now,null));
  }
}

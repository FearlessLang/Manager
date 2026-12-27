package manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

class TaggedTextTest{
  static void example(String text, String tagged){
    assertEquals(tagged, TaggedText.of(text));
    assertEquals(text, TaggedText.read(tagged));
  }
  @Test void theExamplesOfTheDesign(){
    example("C:\\data\\hello", "Str:\"C:\\data\\hello\"");
    example("/x/a\"b", "Str:`/x/a\"b`");
    example("/tmp/a\nb", "Str:\"/tmp/a\" | \"b\"");
    example("/tmp/a\n", "Str:\"/tmp/a\"|");
    example("/x/caf\u00E9", "UStr:\"/x/caf\".u\"00E9\"");
    example("/x/a\uF066b", "UStr:\"/x/a\".u\"F066\"+(\"b\".u)");
    example("/x/a\"b`c", "Str:`/x/a\"b`+\"`c\"");
  }
  @Test void onlyTheTextThatIsWrittenForAPathIsCanonical(){
    var path= Path.of("").toAbsolutePath().resolve("x");
    var tagged= Desk.tagged(path);
    assertTrue(tagged.startsWith("Str:\""), tagged);
    assertTrue(Desk.canonical(tagged));
    var e= tagged.substring("Str:".length());
    var hex= Desk.base16(path).typed();
    List.of("Str: "+e, "Str:"+e+" ", "Str:("+e+")", "Str:"+"(".repeat(200)+e+")".repeat(200), "Str:"+e+"+\"\"", "Str:"+e+"^", "Str:"+e+".u", "UStr:"+e+".u", "UStr:"+e, "UStr:"+e+".u\"\"",
      "Str:"+e.substring(0, e.length()-1)+"\u00E9\"", "UStr:"+e+".u\"D800\"", "UStr:"+e+".u\"110000\"", "UStr:"+e+".u\"e9\"", "Str:"+e.substring(0, e.length()-1), "Str:", "Text:"+e, e,
      hex, hex.toLowerCase(), "Base16:", "Base16:2", "Base16:ZZ").forEach(t -> assertFalse(Desk.canonical(t), t));
  }
}

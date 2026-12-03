package manager;

import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import metaParser.Message;
import tools.Fs;
import tools.PathBytes;
import utils.Range;

/// A path as the files and messages of the manager write it: "Str:" then its text as Str.escape prints it, when every
/// character is in the Fearless character set; else "UStr:" then its text as
/// UStr.escape prints it; else "Base16:" then the units naming it, two uppercase hex digits each.
/// The units of a name are its bytes on Linux and macOS, its 16 bit units on Windows, written little
/// endian. The text of a path is the decoding of its units as UTF-8 (on Windows, as UTF-16): a path
/// is written as text when its units decode, and as "Base16:" otherwise. Any of the three reads back
/// as the same units, whatever file name encoding the reading JVM has.
public final class TaggedText{
  private static final Pattern uCodeText= Pattern.compile("[0-9A-F]{1,6}(?: [0-9A-F]{1,6})*");
  public static String of(String text){ return text.codePoints().allMatch(TaggedText::safe) ? "Str:"+strExpr(text) : "UStr:"+uStr(text.codePoints().toArray()); }
  public static String ofPath(Path p){
    var units= units(p);
    return text(units).map(TaggedText::of).orElseGet(() -> "Base16:"+HexFormat.of().withUpperCase().formatHex(units));
  }
  public static String base16(Path p){ return "Base16:"+HexFormat.of().withUpperCase().formatHex(units(p)); }
  static Path readPath(String tagged, Function<String,? extends RuntimeException> bad){
    if (!tagged.startsWith("Base16:")){ var text= read(tagged, bad); return pathOf(units(text), text, bad); }
    var hex= tagged.substring("Base16:".length());
    if (!hex.matches("(?:[0-9A-F]{2})+")){ throw bad.apply("\""+tagged+"\"\nis malformed: after \"Base16:\" a path is the bytes naming it, each as 2 uppercase hex digits."); }
    return pathOf(HexFormat.of().parseHex(hex), tagged, bad);
  }
  static String read(String text, Function<String,? extends RuntimeException> bad){
    if (text.startsWith("Str:")){ return new Reader("Str:", safeAfter("Str:", text, bad), bad).all(); }
    if (text.startsWith("UStr:")){ return new Reader("UStr:", safeAfter("UStr:", text, bad), bad).all(); }
    throw bad.apply("\""+text+"\"\nis malformed: it starts with \"Str:\", \"UStr:\" or \"Base16:\", then the text written that way.");
  }
  private static String safeAfter(String tag, String text, Function<String,? extends RuntimeException> bad){
    var res= text.substring(tag.length());
    var unsafe= res.codePoints().filter(c -> !safe(c)).findFirst();
    if (unsafe.isEmpty()){ return res; }
    throw bad.apply(Message.displayString(text)+"\nis malformed: after \""+tag+"\" every character is in the Fearless character set, but "+Message.displayChar(unsafe.getAsInt())+" is not.");
  }
  private static boolean safe(int c){ return c < 128 && Fs.allowed.indexOf(c) >= 0; }
  private static boolean surrogate(int c){ return c >= 0xD800 && c <= 0xDFFF; }
  private static byte[] units(Path p){ return Fs.isWindows() ? utf16Units(p.toString()) : PathBytes.of(p); }
  private static byte[] units(String text){ return Fs.isWindows() ? utf16Units(text) : text.getBytes(UTF_8); }
  private static byte[] utf16Units(String s){
    var res= new byte[s.length()*2];
    for (int i : Range.of(0, s.length())){ res[2*i] = (byte)s.charAt(i); res[2*i+1] = (byte)(s.charAt(i) >> 8); }
    return res;
  }
  private static Optional<String> text(byte[] units){
    try{ return Optional.of((Fs.isWindows() ? UTF_16LE : UTF_8).newDecoder().decode(ByteBuffer.wrap(units)).toString()); }
    catch (CharacterCodingException e){ return Optional.empty(); }
  }
  private static Path pathOf(byte[] units, String given, Function<String,? extends RuntimeException> bad){
    if (!Fs.isWindows()){
      for (var b : units){ if (b == 0){ throw new InvalidPathException(given, "Nul character not allowed"); } }
      return PathBytes.path(units);
    }
    if (units.length % 2 != 0){ throw bad.apply("\""+given+"\"\nis malformed: a Windows name is 16 bit units, so its bytes are an even number."); }
    var res= new StringBuilder();
    for (int i= 0; i < units.length; i += 2){ res.append((char)((units[i] & 0xFF) | (units[i+1] & 0xFF) << 8)); }
    return Path.of(res.toString());
  }
  private static String strExpr(String s){
    var parts= List.of(s.split("\n", -1));
    var res= new StringBuilder(lineExpr(parts.getFirst()));
    for (var part : parts.subList(1, parts.size())){
      if (!part.isEmpty()){ res.append(" | ").append(lineExpr(part)); continue; }
      if (res.charAt(res.length()-1) == '|'){ res.append(' '); }
      res.append('|');
    }
    return res.toString();
  }
  private static String lineExpr(String s){
    if (s.indexOf('"') < 0){ return "\""+s+"\""; }
    if (s.indexOf('`') < 0){ return "`"+s+"`"; }
    return String.join("+", delimiterRuns(s).stream().map(TaggedText::lineExpr).toList());
  }
  private static List<String> delimiterRuns(String s){
    var res= new ArrayList<String>();
    var start= 0;
    char seen= 0;
    for (int i : Range.of(0, s.length())){
      var c= s.charAt(i);
      if (c != '"' && c != '`'){ continue; }
      if (seen == 0){ seen = c; continue; }
      if (seen == c){ continue; }
      res.add(s.substring(start, i));
      start = i;
      seen = c;
    }
    if (start < s.length()){ res.add(s.substring(start)); }
    return res;
  }
  private static String uStr(int[] cps){
    var res= new StringBuilder();
    var i= 0;
    do{
      var j= run(cps, i, true);
      var k= run(cps, j, false);
      var hex= k == j ? "" : "\""+Arrays.stream(Arrays.copyOfRange(cps, j, k)).mapToObj("%04X"::formatted).collect(Collectors.joining(" "))+"\"";
      var term= receiver(strExpr(new String(cps, i, j-i)))+".u"+hex;
      res.append(i == 0 ? term : "+("+term+")");
      i = k;
    } while (i < cps.length);
    return res.toString();
  }
  private static int run(int[] cps, int i, boolean safe){
    while (i < cps.length && safe(cps[i]) == safe){ i += 1; }
    return i;
  }
  private static String receiver(String e){
    var oneLiteral= e.length() >= 2 && (e.charAt(0) == '"' || e.charAt(0) == '`') && e.indexOf(e.charAt(0), 1) == e.length()-1;
    return oneLiteral ? e : "("+e+")";
  }
  /// A Fearless string expression of the grammar of taggedText: "..." and `...` joined by +, | and ^ (between two strings, or
  /// closing one), parentheses, and after "UStr:" .u, and .u"..." adding the characters with those code points.
  private static final class Reader{
    private final String tag;
    private final String s;
    private final Function<String,? extends RuntimeException> bad;
    private final StringBuilder out= new StringBuilder();
    private int i;
    private int depth;
    Reader(String tag, String s, Function<String,? extends RuntimeException> bad){ this.tag= tag; this.s= s; this.bad= bad; }
    String all(){
      var u= expr();
      if (i != s.length()){ throw fail("the end of the text"); }
      if (u == tag.equals("UStr:")){ return out.toString(); }
      throw bad.apply("\""+tag+s+"\"\nis malformed: "+(u ? "after \"Str:\" no string is followed by .u." : "after \"UStr:\" every string is followed by .u, like \"caf\".u\"00E9\"."));
    }
    private RuntimeException fail(String expected){ return bad.apply("\""+tag+s+"\"\nis malformed: "+expected+" was expected at offset "+i+" after \""+tag+"\"."); }
    /// Appends the text of the expression: true for a uStr, false for a str.
    private boolean expr(){
      var u= term();
      while (true){
        ws();
        if (i == s.length()){ return u; }
        var c= s.charAt(i);
        if (c == '+'){ i += 1; same(u, term()); continue; }
        if (c == '|' || c == '^'){ i += 1; out.append(c == '|' ? "\n" : "\""); if (atomNext()){ same(u, term()); } continue; }
        if (!u || !dotU()){ return u; }
        codePoints(true);
      }
    }
    private void same(boolean u, boolean other){ if (u != other){ throw fail(u ? "a string followed by .u" : "a string not followed by .u"); } }
    private boolean term(){
      var u= atom();
      if (u || !dotU()){ return u; }
      codePoints(false);
      return true;
    }
    private boolean dotU(){
      ws();
      var at= s.startsWith(".u", i) && !(i+2 < s.length() && Character.isLetterOrDigit(s.charAt(i+2)));
      if (at){ i += 2; }
      return at;
    }
    private boolean atomNext(){
      ws();
      return i < s.length() && "\"`(".indexOf(s.charAt(i)) >= 0;
    }
    private boolean atom(){
      if (!atomNext()){ throw fail("a string \"...\", `...` or (...)"); }
      var open= s.charAt(i++);
      if (open != '('){ out.append(literal(open)); return false; }
      if (++depth > 100){ throw bad.apply("A \""+tag+"\" text is malformed: its parentheses nest at most 100 deep, and the one at offset "+(i-1)+" after \""+tag+"\" is deeper."); }
      var u= expr();
      depth -= 1;
      if (i == s.length() || s.charAt(i) != ')'){ throw fail("')'"); }
      i += 1;
      return u;
    }
    private String literal(char open){
      var end= s.indexOf(open, i);
      if (end < 0 || s.substring(i, end).indexOf('\n') >= 0){ throw fail("the closing "+open+" on the same line"); }
      var res= s.substring(i, end);
      i = end+1;
      return res;
    }
    private void codePoints(boolean required){
      ws();
      var at= i < s.length() && "\"`".indexOf(s.charAt(i)) >= 0;
      if (!at && required){ throw fail("code points \"...\""); }
      if (!at){ return; }
      var body= literal(s.charAt(i++));
      if (!uCodeText.matcher(body).matches()){ throw fail("code points, each as 1 to 6 uppercase hex digits, separated by single spaces,"); }
      var cps= Stream.of(body.split(" ")).mapToInt(h -> Integer.parseInt(h, 16)).toArray();
      if (Arrays.stream(cps).anyMatch(cp -> cp > 0x10FFFF || surrogate(cp))){ throw fail("Unicode scalars (no D800 to DFFF, nothing above 10FFFF)"); }
      out.append(new String(cps, 0, cps.length));
    }
    private void ws(){ while (i < s.length() && s.charAt(i) == ' '){ i += 1; } }
  }
}

package manager;

import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
  static Path readPath(String tagged){
    if (!tagged.startsWith("Base16:")){ return pathOf(units(read(tagged))); }
    return pathOf(HexFormat.of().parseHex(tagged.substring("Base16:".length())));
  }
  static String read(String text){
    if (!text.startsWith("Str:") && !text.startsWith("UStr:")){ throw new IllegalArgumentException(); }
    return new Reader(text.substring(text.indexOf(':')+1)).all();
  }
  private static boolean safe(int c){ return c < 128 && Fs.allowed.indexOf(c) >= 0; }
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
  private static Path pathOf(byte[] units){
    if (!Fs.isWindows()){
      for (var b : units){ if (b == 0){ throw new IllegalArgumentException(); } }
      return PathBytes.path(units);
    }
    if (units.length % 2 != 0){ throw new IllegalArgumentException(); }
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
  /// A Fearless string expression of the grammar of taggedText: "..." and `...` joined by + and | (between two strings, or
  /// closing one), parentheses, and after "UStr:" .u, and .u"..." adding the characters with those code points.
  /// A text that is read is accepted only when TaggedText.of writes it back the same (Desk.canonical): a reading that fails gives no reason.
  //Inputs are within reasonable sizes: the parentheses of a text nest as deep as the stack allows.
  private static final class Reader{
    private final String s;
    private final StringBuilder out= new StringBuilder();
    private int i;
    Reader(String s){ this.s= s; }
    String all(){
      expr();
      if (i != s.length()){ throw new IllegalArgumentException(); }
      return out.toString();
    }
    private boolean expr(){
      var u= term();
      while (true){
        ws();
        if (i == s.length()){ return u; }
        var c= s.charAt(i);
        if (c == '+'){ i += 1; same(u, term()); continue; }
        if (c == '|'){ i += 1; out.append('\n'); if (atomNext()){ same(u, term()); } continue; }
        if (!u || !dotU()){ return u; }
        codePoints(true);
      }
    }
    private void same(boolean u, boolean other){ if (u != other){ throw new IllegalArgumentException(); } }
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
      if (!atomNext()){ throw new IllegalArgumentException(); }
      var open= s.charAt(i++);
      if (open != '('){ out.append(literal(open)); return false; }
      var u= expr();
      if (i == s.length() || s.charAt(i) != ')'){ throw new IllegalArgumentException(); }
      i += 1;
      return u;
    }
    private String literal(char open){
      var end= s.indexOf(open, i);
      if (end < 0 || s.substring(i, end).indexOf('\n') >= 0){ throw new IllegalArgumentException(); }
      var res= s.substring(i, end);
      i = end+1;
      return res;
    }
    private void codePoints(boolean required){
      ws();
      var at= i < s.length() && "\"`".indexOf(s.charAt(i)) >= 0;
      if (!at && required){ throw new IllegalArgumentException(); }
      if (!at){ return; }
      var body= literal(s.charAt(i++));
      if (!uCodeText.matcher(body).matches()){ throw new IllegalArgumentException(); }
      var cps= Stream.of(body.split(" ")).mapToInt(h -> Integer.parseInt(h, 16)).toArray();
      out.append(new String(cps, 0, cps.length));
    }
    private void ws(){ while (i < s.length() && s.charAt(i) == ' '){ i += 1; } }
  }
}

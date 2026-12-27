package manager;

import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import tools.Fs;
import tools.PathBytes;
import utils.Range;

public final class TaggedText{
  private static final Pattern token= Pattern.compile("\\.u\"([^\"]*)\"|\"([^\"]*)\"|`([^`]*)`|\\|");
  public static String of(String text){ return text.codePoints().allMatch(TaggedText::safe) ? "Str:"+strExpr(text) : "UStr:"+uStr(text.codePoints().toArray()); }
  public static String ofPath(Path p){
    var units= units(p);
    return text(units).map(TaggedText::of).orElseGet(() -> "Base16:"+HexFormat.of().withUpperCase().formatHex(units));
  }
  public static String base16(Path p){ return HexFormat.of().withUpperCase().formatHex(units(p)); }
  static Path readPath(String tagged){
    if (!tagged.startsWith("Base16:")){ return pathOf(units(read(tagged))); }
    return pathOf(HexFormat.of().parseHex(tagged.substring("Base16:".length())));
  }
  static String read(String tagged){ return token.matcher(tagged).results().map(TaggedText::decoded).collect(Collectors.joining()); }
  private static String decoded(MatchResult m){
    if (m.group(1) != null){ return Stream.of(m.group(1).split(" ")).map(h -> Character.toString(Integer.parseInt(h, 16))).collect(Collectors.joining()); }
    return m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : "\n";
  }
  private static boolean safe(int c){ return c < 128 && Fs.allowed.indexOf(c) >= 0; }
  private static byte[] units(Path p){ return Fs.isWindows() ? utf16Units(p.toString()) : PathBytes.of(p); }
  private static byte[] units(String text){ return Fs.isWindows() ? utf16Units(text) : text.getBytes(UTF_8); }
  private static byte[] utf16Units(String s){
    var res= ByteBuffer.allocate(2*s.length()).order(ByteOrder.LITTLE_ENDIAN);
    res.asCharBuffer().put(s);
    return res.array();
  }
  private static Optional<String> text(byte[] units){
    try{ return Optional.of((Fs.isWindows() ? UTF_16LE : UTF_8).newDecoder().decode(ByteBuffer.wrap(units)).toString()); }
    catch (CharacterCodingException e){ return Optional.empty(); }
  }
  private static Path pathOf(byte[] units){
    if (!Fs.isWindows()){ return PathBytes.path(units); }
    if (units.length % 2 != 0){ throw new IllegalArgumentException(); }
    return Path.of(ByteBuffer.wrap(units).order(ByteOrder.LITTLE_ENDIAN).asCharBuffer().toString());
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
}

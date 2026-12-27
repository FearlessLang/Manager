package manager;

import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import tools.Fs;
import tools.PathBytes;

public final class TaggedText{
  private static final Pattern token= Pattern.compile("\\.u\"([^\"]*)\"|\"([^\"]*)\"|`([^`]*)`|\\|");
  private static final Pattern oneDelimiter= Pattern.compile("[^\"`]*(?:\"[^`]*|`[^\"]*)");
  private static final Pattern safeThenNot= Pattern.compile("([ -~\n]*)([^ -~\n]*)");
  public static String of(String text){ return text.matches("[ -~\n]*") ? "Str:"+strExpr(text) : "UStr:"+uStr(text); }
  public static String ofPath(Path p){ return text(units(p)).map(TaggedText::of).orElseGet(() -> "Base16:"+base16(p)); }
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
    return oneDelimiter.matcher(s).results().map(m -> lineExpr(m.group())).collect(Collectors.joining("+"));
  }
  private static String uStr(String s){ return safeThenNot.matcher(s).results().filter(m -> m.start() < m.end()).map(TaggedText::uTerm).collect(Collectors.joining()); }
  private static String uTerm(MatchResult m){
    var e= strExpr(m.group(1));
    var hex= m.group(2).codePoints().mapToObj("%04X"::formatted).collect(Collectors.joining(" "));
    var term= (e.matches("\"[^\"]*\"|`[^`]*`") ? e : "("+e+")")+".u"+(hex.isEmpty() ? "" : "\""+hex+"\"");
    return m.start() == 0 ? term : "+("+term+")";
  }
}

package manager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

public sealed interface Info{
  record Empty() implements Info{}
  record Msg(String text) implements Info{ public Msg{ assert !text.isEmpty(); } }
  record Lst(List<Info> es) implements Info{ public Lst{ assert !es.isEmpty(); es= List.copyOf(es); } }
  record Mapping(TreeMap<String,Info> map) implements Info{ public Mapping{ assert !map.isEmpty(); } }
  Info empty= new Empty();
  static Info msg(String text){ return text.isEmpty() ? empty : new Msg(text); }
  static Info list(List<Info> es){ return es.isEmpty() ? empty : new Lst(es); }
  static Info map(Map<String,Info> es){ return es.isEmpty() ? empty : new Mapping(new TreeMap<>(es)); }
  default String text(){ return this instanceof Msg(var t) ? t : ""; }
  default List<Info> es(){ return this instanceof Lst(var es) ? es : List.of(); }
  default TreeMap<String,Info> entries(){ return this instanceof Mapping(var es) ? es : new TreeMap<>(); }
  default Info get(String key){ return entries().getOrDefault(key, empty); }
  default Info with(String key, Info value){
    var res= new TreeMap<>(entries());
    res.put(key, value);
    return map(res);
  }
  default Info without(String key){
    var res= new TreeMap<>(entries());
    res.remove(key);
    return map(res);
  }
  default String str(){
    return switch (this){
      case Empty _ -> "null";
      case Msg(var t) -> quote(t);
      case Lst(var es) -> es.stream().map(Info::str).collect(Collectors.joining(",", "[", "]"));
      case Mapping(var es) -> es.entrySet().stream().map(e -> quote(e.getKey())+":"+e.getValue().str()).collect(Collectors.joining(",", "{", "}"));
    };
  }
  private static String quote(String s){ return "\""+s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")+"\""; }
  static Optional<Info> parse(String text){
    try{
      var p= new InfoParser(text);
      var res= p.value();
      p.skip();
      return p.pos == text.length() ? Optional.of(res) : Optional.empty();
    }
    catch (InfoParser.Bad _){ return Optional.empty(); }
  }
}
final class InfoParser{
  static final class Bad extends RuntimeException{ private static final long serialVersionUID= 1L; }
  final String s;
  int pos= 0;
  InfoParser(String s){ this.s= s; }
  void skip(){ while (pos < s.length() && (s.charAt(pos) == ' ' || s.charAt(pos) == '\n')){ pos += 1; } }
  boolean eat(String token){
    skip();
    if (!s.startsWith(token, pos)){ return false; }
    pos += token.length();
    return true;
  }
  void need(String token){ if (!eat(token)){ throw new Bad(); } }
  Info value(){
    if (eat("null")){ return Info.empty; }
    if (eat("[")){ return list(); }
    if (eat("{")){ return map(); }
    return Info.msg(string());
  }
  Info list(){
    var es= new ArrayList<Info>();
    if (eat("]")){ return Info.empty; }
    do{ es.add(value()); } while (eat(","));
    need("]");
    return Info.list(es);
  }
  Info map(){
    var es= new TreeMap<String,Info>();
    if (eat("}")){ return Info.empty; }
    do{
      var key= string();
      need(":");
      if (es.put(key, value()) != null){ throw new Bad(); }
    } while (eat(","));
    need("}");
    return Info.map(es);
  }
  String string(){
    need("\"");
    var res= new StringBuilder();
    while (true){
      if (pos >= s.length()){ throw new Bad(); }
      var c= s.charAt(pos++);
      if (c == '"'){ return res.toString(); }
      if (c != '\\'){ res.append(Text.allowed(c)); continue; }
      if (pos >= s.length()){ throw new Bad(); }
      var e= s.charAt(pos++);
      res.append(switch (e){ case '\\' -> '\\'; case '"' -> '"'; case 'n' -> '\n'; default -> throw new Bad(); });
    }
  }
}
final class Text{
  static final String allowed= "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+-*/=<>,.;:()[]{}`'\"!?@#$%^&_|~\\ \n";
  static char allowed(char c){
    if (allowed.indexOf(c) < 0 || c == '\n'){ throw new InfoParser.Bad(); }
    return c;
  }
}

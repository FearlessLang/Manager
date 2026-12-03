package manager;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public record Message(Verb verb, List<Target> targets, Optional<Base16> path, List<String> words, Info info){
  public enum Verb{
    EditMetadataFile, EditMetadata, Metadata, Names, Register, Forget, ForgetPath, Kind, Mount, Unmount, Attenuate, Run, Openers, Extensions,
    Compile, Packages, PackageInfo, DeleteCache, Terminate, TerminatePath, Follow, Changes, RefreshCache, Quit
  }
  public record Base16(String hex){
    public String typed(){ return "Base16:"+hex; }
  }
  public sealed interface Target{
    String name();
    String typed();
    record Name(String name) implements Target{ public String typed(){ return "Name("+name+")"; } }
    record Full(String name, Base16 path) implements Target{ public String typed(){ return "Full("+name+" "+path.typed()+")"; } }
  }
  public Message{ targets= List.copyOf(targets); words= List.copyOf(words); }
  static Message of(Verb verb){ return new Message(verb, List.of(), Optional.empty(), List.of(), Info.empty); }
  static Message of(Verb verb, Base16 path){ return new Message(verb, List.of(), Optional.of(path), List.of(), Info.empty); }
  static Message of(Verb verb, Target target, String... words){ return new Message(verb, List.of(target), Optional.empty(), List.of(words), Info.empty); }
  static Message editMetadata(Info info){ return new Message(Verb.EditMetadata, List.of(), Optional.empty(), List.of(), info); }
  public Target target(){ return targets.getFirst(); }
  public Target.Full full(){ return (Target.Full)targets.getFirst(); }
  public Message withTargets(Function<Target,Target> f){ return new Message(verb, targets.stream().map(f).toList(), path, words, info); }
  public String typed(){
    var head= switch (verb){ case EditMetadataFile -> "EditMetadata"; case ForgetPath -> "Forget"; case TerminatePath -> "Terminate"; default -> verb.name(); };
    var tail= switch (verb){
      case EditMetadata -> Stream.of(info.str());
      case Mount -> Stream.of(targets.get(0).typed(), words.get(0), targets.get(1).typed());
      case Attenuate -> Stream.of(target().typed(), words.get(0), String.join(" ", words.subList(1, words.size())));
      case Run -> Stream.of(target().typed(), words.get(0), path.map(Base16::typed).orElse("NoFile"));
      default -> Stream.of(targets.stream().map(Target::typed), path.stream().map(Base16::typed), words.stream()).flatMap(s -> s);
    };
    return Stream.concat(Stream.of(head), tail).reduce((a, b) -> a+" "+b).orElseThrow();
  }
  private static final String name= "[a-z_][a-z0-9_]{0,190}";
  private static final String pkg= "[a-z][a-z0-9_]*";
  private static final String type= pkg+"\\._*[A-Z][A-Za-z0-9_]*'*";
  private static final String hex= "(?:[0-9A-F]{2})+";
  private static final String b16= "Base16:("+hex+")";
  private static final String target= "(Name\\("+name+"\\)|Full\\("+name+" Base16:"+hex+"\\))";
  private static final Pattern reserved= Pattern.compile("con|prn|aux|nul|com[1-9]|lpt[1-9]");
  private static final Pattern nameTarget= Pattern.compile("Name\\(("+name+")\\)");
  private static final Pattern fullTarget= Pattern.compile("Full\\(("+name+") "+b16+"\\)");
  private record Form(Pattern pattern, Function<Matcher,Message> make){
    Form(String regex, Function<Matcher,Message> make){ this(Pattern.compile(regex, Pattern.DOTALL), make); }
  }
  private static Target target(String text){
    var n= nameTarget.matcher(text);
    if (n.matches()){ return new Target.Name(n.group(1)); }
    var f= fullTarget.matcher(text);
    assert f.matches();
    return new Target.Full(f.group(1), new Base16(f.group(2)));
  }
  private static Form onTarget(Verb verb, String regexTail){
    return new Form(verb.name()+" "+target+regexTail, m -> Message.of(verb, target(m.group(1)), IntStream.rangeClosed(2, m.groupCount()).mapToObj(m::group).toArray(String[]::new)));
  }
  private static Form onPath(String head, Verb verb){ return new Form(head+" "+b16, m -> Message.of(verb, new Base16(m.group(1)))); }
  private static final List<Form> forms= List.of(
    onPath("EditMetadata", Verb.EditMetadataFile),
    new Form("Metadata", _ -> Message.of(Verb.Metadata)),
    new Form("Names", _ -> Message.of(Verb.Names)),
    onPath("Register", Verb.Register),
    onTarget(Verb.Forget, ""),
    onPath("Forget", Verb.ForgetPath),
    onTarget(Verb.Kind, " (idle|code|data)"),
    new Form("Mount "+target+" ("+type+") "+target, m -> new Message(Verb.Mount, List.of(target(m.group(1)), target(m.group(3))), Optional.empty(), List.of(m.group(2)), Info.empty)),
    onTarget(Verb.Unmount, " ("+type+")"),
    new Form("Attenuate "+target+" ("+type+") ((?:"+type+"(?: "+type+")*)?)", m -> new Message(Verb.Attenuate, List.of(target(m.group(1))), Optional.empty(),
      Stream.concat(Stream.of(m.group(2)), Stream.of(m.group(3).split(" ")).filter(w -> !w.isEmpty())).toList(), Info.empty)),
    new Form("Run "+target+" ("+type+") (?:NoFile|"+b16+")", m -> new Message(Verb.Run, List.of(target(m.group(1))), Optional.ofNullable(m.group(3)).map(Base16::new), List.of(m.group(2)), Info.empty)),
    onPath("Openers", Verb.Openers),
    new Form("Extensions", _ -> Message.of(Verb.Extensions)),
    onTarget(Verb.Compile, ""),
    onTarget(Verb.Packages, ""),
    onTarget(Verb.PackageInfo, " ("+pkg+")"),
    onTarget(Verb.DeleteCache, ""),
    onTarget(Verb.Terminate, ""),
    onPath("Terminate", Verb.TerminatePath),
    onTarget(Verb.Follow, ""),
    new Form("Changes", _ -> Message.of(Verb.Changes)),
    new Form("RefreshCache", _ -> Message.of(Verb.RefreshCache)),
    new Form("Quit", _ -> Message.of(Verb.Quit)));
  private static final Pattern projectName= Pattern.compile(name);
  private static final Pattern typeName= Pattern.compile(type);
  public static boolean isProjectName(String s){ return projectName.matcher(s).matches() && !reserved.matcher(s).matches(); }
  public static boolean isTypeName(String s){ return typeName.matcher(s).matches() && !reserved.matcher(s.substring(0, s.indexOf('.'))).matches(); }
  public static Optional<Message> parse(String text){
    for (var f : forms){
      var m= f.pattern().matcher(text);
      if (m.matches()){ return Optional.of(f.make().apply(m)).filter(Message::namesOk).filter(Message::pathsOk).map(Message::samePaths); }
    }
    var head= "EditMetadata ";
    if (!text.startsWith(head)){ return Optional.empty(); }
    var rest= text.substring(head.length());
    return Info.parse(rest).filter(i -> i.str().equals(rest)).map(Message::editMetadata);
  }
  private Stream<Base16> base16s(){ return Stream.concat(targets.stream().filter(t -> t instanceof Target.Full).map(t -> ((Target.Full)t).path()), path.stream()); }
  private boolean pathsOk(){ return base16s().allMatch(Desk::valid); }
  /// Two Base16 that encode the same path are the same Base16.
  private Message samePaths(){
    Function<Target,Target> same= t -> t instanceof Target.Full(var n, var b) ? new Target.Full(n, Desk.base16(Desk.path(b))) : t;
    return new Message(verb, targets.stream().map(same).toList(), path.map(b -> Desk.base16(Desk.path(b))), words, info);
  }
  private boolean namesOk(){
    var names= Stream.concat(targets.stream().map(Target::name), words.stream().filter(w -> verb != Verb.Kind).map(w -> w.split("\\.")[0]));
    return names.noneMatch(n -> reserved.matcher(n).matches());
  }
}

module FearlessManager{
  requires transitive Coordinator;
  requires fileassociations;
  requires io.github.humbleui.skija.shared;
  requires io.github.humbleui.types;
  requires java.desktop;
  exports manager;
}

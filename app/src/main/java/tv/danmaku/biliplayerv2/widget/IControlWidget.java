package tv.danmaku.biliplayerv2.widget;

/**
 * Compile-time mirror of the host's control-widget marker interface.
 *
 * The player casts every child of its control containers to this type when it
 * rebuilds them, so an injected row has to implement it. The real interface
 * lives in the host dex and is what the module's bytecode links against; this
 * stub only exists so the Kotlin proxy class can declare the interface.
 *
 * It deliberately declares no members: the host's extra methods have default
 * implementations (`bindToView`, `onWidgetActive`), and
 * {@code bindPlayerContainer} takes a type the module only needs as a
 * descriptor, see {@code tv.danmaku.biliplayerv2.PlayerContainer}.
 */
public interface IControlWidget {
}

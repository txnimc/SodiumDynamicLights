package toni.sodiumdynamiclights.playtest;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;

/** A command source that keeps what a command says back: its success messages, and its failures (shown in red). */
final class CommandCapture implements CommandSource {
    record Line(String text, boolean failure) {
    }

    private static final TextColor RED = TextColor.fromLegacyFormat(ChatFormatting.RED);
    final List<Line> lines = new ArrayList<>();

    @Override
    public void sendSystemMessage(Component message) {
        TextColor color = message.getStyle().getColor();
        lines.add(new Line(message.getString(), RED != null && RED.equals(color)));
    }

    @Override
    public boolean acceptsSuccess() {
        return true;
    }

    @Override
    public boolean acceptsFailure() {
        return true;
    }

    @Override
    public boolean shouldInformAdmins() {
        return false;
    }

    boolean failed() {
        return lines.stream().anyMatch(Line::failure);
    }

    /**
     * Failed for a reason other than "nothing to change": 26.x reports {@code /time set} and {@code /gamerule} to the
     * value they already have as an error ("... is already set to ..."), which a script re-run in the same world hits.
     */
    boolean failedForReal() {
        return lines.stream().anyMatch(l -> l.failure() && !l.text().contains(" already set to "));
    }

    String text() {
        StringBuilder b = new StringBuilder();
        for (Line l : lines) b.append(b.length() == 0 ? "" : " | ").append(l.failure ? "ERROR " : "").append(l.text);
        return b.toString();
    }
}

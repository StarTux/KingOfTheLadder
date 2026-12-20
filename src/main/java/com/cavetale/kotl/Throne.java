package com.cavetale.kotl;

import com.cavetale.mytems.Mytems;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import static com.cavetale.kotl.KOTLPlugin.YELLOW2;
import static net.kyori.adventure.text.Component.text;
import static net.kyori.adventure.text.Component.textOfChildren;
import static net.kyori.adventure.text.format.NamedTextColor.*;
import static net.kyori.adventure.title.Title.Times.times;
import static net.kyori.adventure.title.Title.title;

/**
 * Keep track of who is king, and who is about to be.
 *
 * A player claims the throne by being alone in the goal.  The king
 * loses it when they are gone from the goal for too long.
 */
@Getter @RequiredArgsConstructor
public final class Throne {
    // Alone in the goal until crowned
    public static final int CLAIM_TICKS = 3 * 20;
    // Out of the goal until dethroned
    public static final int AWAY_TICKS = 3 * 20;
    // The crown softens slaps and wears off over time
    public static final double MIN_SLAP_FORCE = 0.3;
    public static final int PROTECTION_TICKS = 30 * 20;
    // The last slap must be this recent when the king leaves the goal
    public static final int SLAP_CREDIT_TICKS = 5 * 20;
    // Bonus for dethroning
    public static final int BONUS_MIN_REIGN = 5; // seconds
    public static final int BONUS_BASE = 5; // points
    public static final int BONUS_REIGN_DIVISOR = 5; // seconds per extra point
    public static final int BONUS_MAX = 15; // points

    private final Game game;
    // King
    private UUID king;
    private int reignTicks;
    private int awayTicks;
    private ItemStack oldHelmet;
    // Last player to slap the king
    private UUID slapper;
    private int slapTicks;
    // Next king
    private UUID claimant;
    private int claimTicks;
    private boolean contested;

    public boolean isKing(Player player) {
        return player.getUniqueId().equals(king);
    }

    public boolean isKingAway() {
        return king != null && awayTicks > 0;
    }

    /**
     * Force multiplier when this player is slapped.
     */
    public double getSlapForce(Player target) {
        if (!isKing(target)) return 1.0;
        final double wear = Math.min(1.0, (double) reignTicks / (double) PROTECTION_TICKS);
        return MIN_SLAP_FORCE + (1.0 - MIN_SLAP_FORCE) * wear;
    }

    protected void onSlap(Player target, Player damager) {
        if (!isKing(target)) return;
        slapper = damager.getUniqueId();
        slapTicks = 0;
    }

    protected void tick(List<Player> goalPlayers) {
        contested = goalPlayers.size() > 1;
        tickKing(goalPlayers);
        tickClaim(goalPlayers);
    }

    private void tickKing(List<Player> goalPlayers) {
        if (king == null) return;
        reignTicks += 1;
        slapTicks += 1;
        final Player player = Bukkit.getPlayer(king);
        if (player == null || !player.getWorld().equals(game.getWorld()) || Game.isSpectating(player)) {
            dethrone();
        } else if (goalPlayers.contains(player)) {
            awayTicks = 0;
        } else {
            awayTicks += 1;
            if (awayTicks >= AWAY_TICKS) dethrone();
        }
    }

    private void tickClaim(List<Player> goalPlayers) {
        if (contested) {
            // Pause the claim unless the claimant was removed
            if (goalPlayers.stream().noneMatch(p -> p.getUniqueId().equals(claimant))) resetClaim();
            return;
        }
        if (goalPlayers.isEmpty() || isKing(goalPlayers.get(0))) {
            resetClaim();
            return;
        }
        final Player player = goalPlayers.get(0);
        if (!player.getUniqueId().equals(claimant)) {
            claimant = player.getUniqueId();
            claimTicks = 0;
        }
        claimTicks += 1;
        if (claimTicks >= CLAIM_TICKS) crown(player);
    }

    private void resetClaim() {
        claimant = null;
        claimTicks = 0;
    }

    private void crown(Player player) {
        dethrone();
        resetClaim();
        king = player.getUniqueId();
        oldHelmet = player.getInventory().getHelmet();
        player.getInventory().setHelmet(Mytems.GOLDEN_CROWN.createItemStack());
        player.setGlowing(true);
        for (Player other : game.getWorld().getPlayers()) {
            other.showTitle(
                title(
                    text(player.getName(), YELLOW2),
                    textOfChildren(Mytems.GOLD_VOTE_TROPHY, text(" The new King!", GOLD)),
                    times(Duration.ZERO, Duration.ofMillis(1500), Duration.ZERO)
                )
            );
            other.playSound(other.getEyeLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.MASTER, 0.5f, 1.5f);
        }
    }

    /**
     * End the current reign and reward the player who caused it.
     */
    protected void dethrone() {
        if (king == null) return;
        final Player oldKing = Bukkit.getPlayer(king);
        final int reignSeconds = (reignTicks - awayTicks) / 20;
        final boolean deserved = slapper != null
            && slapTicks - awayTicks <= SLAP_CREDIT_TICKS
            && reignSeconds >= BONUS_MIN_REIGN;
        final Player winner = deserved ? Bukkit.getPlayer(slapper) : null;
        clear();
        for (Player other : game.getWorld().getPlayers()) {
            other.playSound(other.getEyeLocation(), Sound.ENTITY_ITEM_BREAK, SoundCategory.MASTER, 0.5f, 0.75f);
        }
        if (winner == null) return;
        final int bonus = Math.min(BONUS_MAX, BONUS_BASE + reignSeconds / BONUS_REIGN_DIVISOR);
        game.addPoints(winner, bonus);
        winner.sendMessage(
            textOfChildren(
                Mytems.GOLD_VOTE_TROPHY,
                text(" You dethroned " + (oldKing != null ? oldKing.getName() : "the King") + "! ", GOLD),
                text("+" + bonus + " points", YELLOW2)
            )
        );
    }

    /**
     * Take away the crown and forget everything, without rewards.
     */
    protected void clear() {
        final Player player = king != null ? Bukkit.getPlayer(king) : null;
        if (player != null) removeCrown(player);
        king = null;
        reignTicks = 0;
        awayTicks = 0;
        oldHelmet = null;
        slapper = null;
        slapTicks = 0;
        contested = false;
        resetClaim();
    }

    private void removeCrown(Player player) {
        player.setGlowing(false);
        final PlayerInventory inventory = player.getInventory();
        if (Mytems.GOLDEN_CROWN.isItem(inventory.getHelmet())) {
            inventory.setHelmet(oldHelmet);
        }
    }
}

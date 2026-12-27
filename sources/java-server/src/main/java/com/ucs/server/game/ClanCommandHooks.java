package com.ucs.server.game;

import com.ucs.server.model.PlayerState;

/** Optional bridge used by {@link CommandDispatcher} for clan-related command side effects. */
public interface ClanCommandHooks {

    ClanCommandHooks NONE = new ClanCommandHooks() {
    };

    /** Command 511/540 RequestAllianceUnits: creates a clan reinforcement request. */
    default void onRequestAllianceUnits(PlayerState player, String message) {
    }

    /** Command 574 ChallangeCommand: posts a friendly challenge in the clan chat. */
    default void onChallenge(PlayerState player, String message, int layoutId) {
    }

    /** Command 560 StartClanWarCommand: safe LAN war stub. */
    default void onStartClanWar(PlayerState player) {
    }

    /** Command 537 SendAllianceMailCommand (or packet 14312): clan mail entry. */
    default void onAllianceMail(PlayerState player, String message) {
    }

    /** Command 570 TogglePlayerWarStateCommand / packet 14701: war preference changed. */
    default void onWarPreferenceChanged(PlayerState player, int warPreference) {
    }
}

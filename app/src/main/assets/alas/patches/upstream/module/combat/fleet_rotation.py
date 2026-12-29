# -*- coding: utf-8 -*-
"""
Fleet rotation and auto formation for ALAS campaign tasks.

Two modes are supported:
- Backup fleets (highest priority): before a campaign map is entered, predict
  emotion reduction for the next map (ALAS native Emotion.check_reduce). If
  the active fleet would fall below its configured Emotion Control limit,
  switch the active role's fleet slot to the next eligible fleet in
  Fleet_BackupFleets (e.g. "3,4,5": fleet 3 -> fleet 4 -> fleet 5). A low-mood
  popup from the game also rotates to the next eligible slot. When
  Fleet_BackupFleets is configured, this mode is used exclusively and the two
  fleet roles are never swapped.
- Auto formation (Farm mode on hard campaigns without Fleet_BackupFleets):
  Fleet_CrossFleet is the standby cross-fleet support fleet. Fleet_BattleFleet
  is the battle fleet; before sortie its lineup is filled with the game's
  Recommend button. When its emotion is insufficient for the next map, or the
  game itself reports a low-mood warning, the two roles are swapped: the
  low-mood battle fleet becomes the standby cross-fleet support fleet and
  rests, while the other fleet becomes the new battle fleet and is cleared +
  filled via Recommend.

State is persisted in the task's Storage.Storage dictionary, so values survive
task restarts while inactive fleets recover naturally.
"""
import copy
import re
from datetime import datetime

from module.logger import logger

DEFAULT_EMOTION = 119
ROTATION_STORAGE_KEY = 'FleetRotation'


def campaign_is_hard(name):
    """Whether an ALAS campaign stage name is a hard-mode stage."""
    text = str(name or '').strip().lower()
    if not text:
        return False
    if text.startswith(('ht', 'cs', 'ds')):
        return True
    return text[0] in ('c', 'd')


class FleetRotation:
    def __init__(self, emotion):
        """
        Args:
            emotion (Emotion): The owner Emotion instance.
        """
        self.emotion = emotion

    @property
    def config(self):
        return self.emotion.config

    @staticmethod
    def parse_slots(value):
        """
        Parse fleet numbers from strings like "3,4,5", "3，4，5", "3 4 5".
        Only 1-6 are valid; duplicates are removed while preserving order.
        """
        if value is None:
            return []
        if isinstance(value, (list, tuple)):
            tokens = value
        else:
            text = str(value).strip()
            if not text:
                return []
            tokens = re.split(r'[\s,，、;；]+', text)
        slots = []
        for token in tokens:
            try:
                slot = int(token)
            except (TypeError, ValueError):
                continue
            if 1 <= slot <= 6 and slot not in slots:
                slots.append(slot)
        return slots

    def role(self):
        """
        The fleet role (1 or 2) whose slot is rotated.
        For two-fleet maps, the mob fleet is rotated while the boss fleet stays
        on its configured slot. For single-fleet maps, the active fleet is used.
        """
        method = getattr(self.config, 'Fleet_FleetOrder', 'fleet1_mob_fleet2_boss')
        if method == 'fleet1_mob_fleet2_boss':
            return 1
        if method == 'fleet1_boss_fleet2_mob':
            return 2
        if method == 'fleet1_all_fleet2_standby':
            return 1
        if method == 'fleet1_standby_fleet2_all':
            return 2
        return 1

    @property
    def backup_slots(self):
        """Fleet slots listed in Fleet_BackupFleets, e.g. [3, 4, 5]."""
        return self.parse_slots(getattr(self.config, 'Fleet_BackupFleets', '') or '')

    @property
    def backup_enabled(self):
        """Fleet_BackupFleets rotation is configured and takes precedence."""
        return bool(self.backup_slots)

    @property
    def enabled(self):
        return self.backup_enabled or self.auto_enabled

    # ------------------------------------------------------------------
    # Auto formation (game Recommend button)
    # ------------------------------------------------------------------
    def _selected_fleet(self, attr):
        try:
            return int(getattr(self.config, attr, 0) or 0)
        except (TypeError, ValueError):
            return 0

    def battle_role(self):
        """
        The fleet role (1 or 2) selected as battle fleet by Fleet_BattleFleet.
        Returns 0 if Fleet_CrossFleet / Fleet_BattleFleet are invalid or equal.
        """
        battle = self._selected_fleet('Fleet_BattleFleet')
        cross = self._selected_fleet('Fleet_CrossFleet')
        if battle not in (1, 2) or cross not in (1, 2) or battle == cross:
            return 0
        return battle

    def support_role(self):
        """The fixed cross-fleet support role (the other fleet)."""
        role = self.battle_role()
        return 3 - role if role else 0

    @property
    def auto_configured(self):
        """User selected two different fleets for cross-fleet support and battle."""
        return getattr(self.config, 'Fleet_BattleMode', 'farm') == 'farm' and self.battle_role() in (1, 2)

    @property
    def auto_enabled(self):
        # Backup fleets take precedence: when Fleet_BackupFleets is configured
        # (e.g. "3,4,5"), the task rotates fleet slots in that list and never
        # swaps the two fleet roles via Recommend formation. Auto formation is
        # only used on hard campaigns without a backup fleet list.
        return (
            not self.backup_enabled
            and self.auto_configured
            and campaign_is_hard(getattr(self.config, 'Campaign_Name', ''))
        )

    @property
    def auto_invalid(self):
        """Farm mode on hard campaign but the selected fleets conflict/invalid."""
        return (
            not self.backup_enabled
            and getattr(self.config, 'Fleet_BattleMode', 'farm') == 'farm'
            and campaign_is_hard(getattr(self.config, 'Campaign_Name', ''))
            and self.battle_role() == 0
        )

    def _auto_key(self):
        return f'auto:b{self.battle_role()}c{self.support_role()}'

    def _auto_set_order(self, role):
        """Set FleetOrder so that only the battle fleet fights; the cross-fleet support fleet stays standby."""
        method = 'fleet1_all_fleet2_standby' if role == 1 else 'fleet1_standby_fleet2_all'
        if getattr(self.config, 'Fleet_FleetOrder', None) != method:
            setattr(self.config, 'Fleet_FleetOrder', method)
            logger.info(f'[AutoFormation] Fleet order set to {method} '
                        f'(battle fleet {role}, cross-fleet support fleet {3 - role} standby)')

    def _reset_emotion(self, role, now):
        fleet = self.emotion.fleets[role - 1]
        value = self._default_value(fleet)
        self.config.set_record(
            **{
                self._emotion_value_attr(role): int(value),
                self._emotion_record_attr(role): now,
            }
        )
        fleet.current = int(value)

    def _auto_new_state(self, now):
        role = self.battle_role()
        support = self.support_role()
        state = {
            'mode': 'auto',
            'key': self._auto_key(),
            'battle_role': role,
            'support_role': support,
            'role': role,
            'pending_recommend': [role],
            'pending_exit': True,
        }
        self._auto_set_order(role)
        self._reset_emotion(role, now)
        self._write_storage(state)
        logger.info(
            f'[AutoFormation] Battle fleet {role}, cross-fleet support fleet {support} standby, '
            f'order {self.config.Fleet_FleetOrder}, recommend battle fleet {role} only'
        )
        return state

    def _auto_state(self, initialize=True):
        storage = self._read_storage()
        state = storage.get(ROTATION_STORAGE_KEY)
        key = self._auto_key()
        if isinstance(state, dict) and state.get('mode') == 'auto' and state.get('key') == key:
            return copy.deepcopy(state)
        if not initialize:
            return None
        return self._auto_new_state(datetime.now().replace(microsecond=0))

    @staticmethod
    def _normalize_roles(roles):
        result = []
        for item in roles or []:
            try:
                role = int(item)
            except (TypeError, ValueError):
                continue
            if role in (1, 2) and role not in result:
                result.append(role)
        return result

    def auto_pending_recommend(self, initialize=True):
        """
        Returns the battle fleet role that needs the game's Recommend button
        clicked before entering the next map. The standby cross-fleet support
        fleet is never included.
        """
        if not self.auto_enabled:
            return []
        state = self._auto_state(initialize=initialize)
        if not isinstance(state, dict):
            return []
        role = self.battle_role()
        pending = self._normalize_roles(state.get('pending_recommend'))
        return [item for item in pending if item == role]

    def auto_complete_recommend(self, roles):
        """Clear completed Recommend requests from persistent state."""
        state = self._auto_state(initialize=False)
        if not isinstance(state, dict):
            return
        done = set(self._normalize_roles(roles))
        pending = [role for role in self._normalize_roles(state.get('pending_recommend')) if role not in done]
        state['pending_recommend'] = pending
        self._write_storage(state)
        logger.info(f'[AutoFormation] Recommended fleets {sorted(done)}, pending {pending}')

    def _switch_battle_fleet(self, now, reason, detail=None):
        """
        Switch the battle fleet to the other fleet.

        The low-mood battle fleet becomes the standby cross-fleet support
        fleet (never cleared) and rests; the other fleet becomes the new
        battle fleet and will be cleared + refreshed via Recommend.

        Args:
            now (datetime.datetime): Current time.
            reason (str): Short reason stored in state and printed in logs.
            detail (str): Optional extra log detail.

        Returns:
            bool: True if switched.
        """
        state = self._auto_state(initialize=True)
        old_role = self.battle_role()
        old_support = self.support_role()
        old_value = self.emotion.fleets[old_role - 1].current
        previous_count = 0
        if isinstance(state, dict):
            previous_count = int(state.get('low_emotion_count', 0) or 0)

        self.config.Fleet_BattleFleet = int(old_support)
        self.config.Fleet_CrossFleet = int(old_role)
        new_state = self._auto_new_state(now)
        new_state['low_emotion_at'] = now.isoformat()
        new_state['low_emotion_count'] = previous_count + 1
        new_state['low_emotion_reason'] = reason
        new_state['switched_from'] = int(old_role)
        self._write_storage(new_state)

        suffix = f' ({detail})' if detail else ''
        logger.warning(
            f'[AutoFormation] {reason}{suffix}: switch battle fleet {old_role} -> {old_support}; '
            f'fleet {old_role} (emotion {old_value}) rests as cross-fleet support, '
            f'fleet {old_support} will be refreshed via Recommend'
        )
        return True

    def _prepare_auto(self, battle_reductions):
        now = datetime.now().replace(microsecond=0)
        state = self._auto_state(initialize=True)
        role = self.battle_role()

        self._auto_set_order(role)
        fleet = self.emotion.fleets[role - 1]
        expected = int(sum(battle_reductions))
        if expected <= 0:
            self._write_storage(state)
            return False

        if fleet.current - expected >= fleet.limit:
            self._write_storage(state)
            return False

        old_value = fleet.current
        # Emotion cannot handle the next map: switch to the other fleet so the
        # low-mood fleet rests as the standby cross-fleet support fleet.
        self._switch_battle_fleet(
            now,
            'emotion_insufficient',
            detail=(
                f'battle fleet {role} emotion {old_value} cannot handle next map '
                f'(limit {fleet.limit}, expected reduce {expected})'
            ),
        )
        return True

    def auto_force_refresh(self, reason='low_emotion_popup'):
        """
        The game itself reported a low-mood warning for the battle fleet.
        Cancel was already clicked by the caller; switch the battle fleet to
        the other fleet so the low-mood fleet rests as the standby
        cross-fleet support fleet and the other fleet is refreshed via
        Recommend.
        """
        if not self.auto_enabled:
            return False
        now = datetime.now().replace(microsecond=0)
        return self._switch_battle_fleet(now, reason)

    def force_low_emotion_switch(self, reason='low_emotion_popup'):
        """
        The game itself reported a low-mood warning for the active fleet.
        Cancel was already clicked by the caller.

        - Backup fleets mode: the stored emotion of the current slot is
          clamped below its limit and the rotation moves to the next eligible
          slot in Fleet_BackupFleets (e.g. 3 -> 4 -> 5).
        - Auto formation mode: swap the battle fleet to the other role.

        Returns:
            bool: True if switched.
        """
        if self.backup_enabled:
            return self._prepare_backup((0, 0), forced=True, reason=reason)
        if self.auto_enabled:
            now = datetime.now().replace(microsecond=0)
            return self._switch_battle_fleet(now, reason)
        return False

    @staticmethod
    def _slot_attr(role):
        return f'Fleet_Fleet{role}'

    @staticmethod
    def _emotion_value_attr(role):
        return f'Emotion_Fleet{role}Value'

    @staticmethod
    def _emotion_record_attr(role):
        return f'Emotion_Fleet{role}Record'

    def _read_storage(self):
        try:
            storage = getattr(self.config, 'Storage_Storage', None)
            if isinstance(storage, dict):
                return copy.deepcopy(storage)
        except Exception:
            pass
        return {}

    def _write_storage(self, state):
        storage = self._read_storage()
        storage[ROTATION_STORAGE_KEY] = state
        self.config.Storage_Storage = storage

    def consume_pending_exit(self):
        """
        Returns True once after a fleet switch so the caller can leave the
        auto-search "continue" menu and re-enter fleet preparation with the
        newly selected fleet slot.
        """
        storage = self._read_storage()
        state = storage.get(ROTATION_STORAGE_KEY)
        if not isinstance(state, dict) or not state.get('pending_exit'):
            return False
        state['pending_exit'] = False
        self._write_storage(state)
        return True

    @staticmethod
    def _default_value(fleet):
        return min(DEFAULT_EMOTION, fleet.max)

    @staticmethod
    def _recover_value(fleet, value, record_ts, now_ts):
        recover_count = int(now_ts) // 360 - int(record_ts) // 360
        recover_count = max(recover_count, 0)
        return min(max(int(value), 0) + fleet.speed * recover_count, fleet.max)

    def _saved_value(self, state, fleet, slot, now_ts):
        item = state.get('values', {}).get(str(slot))
        if not isinstance(item, dict) or 'value' not in item:
            return None
        return self._recover_value(
            fleet,
            item['value'],
            item.get('record', now_ts),
            now_ts,
        )

    @staticmethod
    def _save_slot_value(state, slot, value, now_ts):
        values = state.setdefault('values', {})
        values[str(slot)] = {
            'value': int(value),
            'record': now_ts,
        }

    def _ensure_standby_distinct(self, role, active_slot):
        """
        In all/standby orders the other role is only a standby fleet shown in
        the fleet preparation page. Keep its slot different from the active
        rotating slot, otherwise both fleet cards would select the same game
        fleet. Mob+boss orders keep the other role as a fixed fighting fleet
        and are never touched here.
        """
        order = getattr(self.config, 'Fleet_FleetOrder', '')
        if order not in ('fleet1_all_fleet2_standby', 'fleet1_standby_fleet2_all'):
            return
        other = 3 - role
        other_attr = self._slot_attr(other)
        try:
            other_slot = int(getattr(self.config, other_attr))
        except (TypeError, ValueError):
            other_slot = 0
        if 1 <= other_slot <= 6 and other_slot != int(active_slot):
            return
        used = set(self.backup_slots)
        used.add(int(active_slot))
        for slot in range(6, 0, -1):
            if slot not in used:
                setattr(self.config, other_attr, int(slot))
                logger.info(
                    f'[FleetRotation] Standby fleet {other} slot {other_slot} conflicts with '
                    f'active fleet {active_slot}, set standby fleet {other} to fleet {slot}'
                )
                return

    def _switch(self, role, fleet, state, old_slot, new_slot, new_value, now):
        """
        Apply a new fleet slot to config and make the role's Emotion record
        represent the new fleet's recovered emotion.
        """
        now_ts = now.timestamp()
        self._save_slot_value(state, old_slot, fleet.current, now_ts)
        setattr(self.config, self._slot_attr(role), int(new_slot))
        self._ensure_standby_distinct(role, new_slot)
        self.config.set_record(
            **{
                self._emotion_value_attr(role): int(new_value),
                self._emotion_record_attr(role): now,
            }
        )
        fleet.current = int(new_value)

    def prepare_before_map(self, battle_reductions):
        """
        Check rotation before entering the next map.

        Args:
            battle_reductions (tuple[int, int]): Expected emotion reduction
                for fleet role 1 and 2, already multiplied by battles.

        Returns:
            bool: True if the active fleet slot was switched.
        """
        if self.backup_enabled:
            return self._prepare_backup(battle_reductions)
        if self.auto_enabled:
            return self._prepare_auto(battle_reductions)
        return False

    def _prepare_backup(self, battle_reductions, forced=False, reason=None):
        """
        Rotate the active fleet role through Fleet_BackupFleets slots.

        Args:
            battle_reductions (tuple[int, int]): Expected emotion reduction
                for fleet role 1 and 2.
            forced (bool): True when the game itself reported a low-mood
                warning for the current fleet, so the current slot must be
                left even if its stored emotion looks sufficient.
            reason (str): Log reason for forced switches.

        Returns:
            bool: True if the active fleet slot was switched.
        """
        slots = self.backup_slots
        if not slots:
            return False

        role = self.role()
        expected = int(battle_reductions[role - 1]) if battle_reductions else 0
        if not forced and expected <= 0:
            # This role does not fight in the next map (e.g. single fleet mode
            # or a one-battle map where the mob fleet has 0 battles).
            return False

        fleet = self.emotion.fleets[role - 1]
        slot_attr = self._slot_attr(role)
        try:
            current_slot = int(getattr(self.config, slot_attr))
        except (TypeError, ValueError):
            current_slot = 0

        now = datetime.now().replace(microsecond=0)
        now_ts = now.timestamp()
        storage = self._read_storage()
        old_state = storage.get(ROTATION_STORAGE_KEY)
        order_key = f"{role}:{','.join(str(s) for s in slots)}"
        if not isinstance(old_state, dict) or old_state.get('key') != order_key:
            state = {
                'key': order_key,
                'role': role,
                'slots': slots,
                'values': {},
                'pending_exit': False,
            }
        else:
            state = copy.deepcopy(old_state)
            state.setdefault('values', {})
            state.setdefault('pending_exit', False)
            state['role'] = role
            state['slots'] = slots

        def persist():
            self._write_storage(state)

        # Rotation list takes precedence over the configured Fleet1/Fleet2 slot
        # for the rotating role. Start from the first listed fleet (e.g. 3 in
        # "3,4,5") if the current configured slot is not in the list.
        if current_slot not in slots:
            target = slots[0]
            target_value = self._saved_value(state, fleet, target, now_ts)
            if target_value is None:
                target_value = self._default_value(fleet)
            self._switch(role, fleet, state, current_slot, target, target_value, now)
            state['pending_exit'] = True
            persist()
            logger.info(
                f'[FleetRotation] Start rotation: fleet {current_slot} -> '
                f'fleet {target}, order: {slots}'
            )
            return True

        if forced:
            # The game itself reported a low-mood warning for this fleet, so
            # its stored emotion is outdated/too high. Clamp it below the
            # limit so the selection below leaves this fleet slot.
            fleet.current = min(int(fleet.current), int(fleet.limit) - 1)

        # Save current fleet's recovered value before checking next map.
        self._save_slot_value(state, current_slot, fleet.current, now_ts)

        # Current fleet can handle the next map without violating its limit.
        if not forced and fleet.current - expected >= fleet.limit:
            persist()
            return False

        current_index = slots.index(current_slot)
        candidates = slots[current_index + 1:] + slots[:current_index]
        chosen = None
        chosen_value = None
        for slot in candidates:
            value = self._saved_value(state, fleet, slot, now_ts)
            if value is None:
                value = self._default_value(fleet)
            if value - expected >= fleet.limit:
                chosen = slot
                chosen_value = value
                break

        if chosen is not None:
            old_value = fleet.current
            self._switch(role, fleet, state, current_slot, chosen, chosen_value, now)
            state['pending_exit'] = True
            persist()
            if forced:
                logger.warning(
                    f'[FleetRotation] {reason or "Low emotion popup"}: fleet {current_slot} '
                    f'reported low emotion by game, switch to fleet {chosen} '
                    f'(emotion {chosen_value})'
                )
            else:
                logger.info(
                    f'[FleetRotation] Fleet {current_slot} emotion {old_value} cannot '
                    f'handle next map (limit {fleet.limit}, expected reduce {expected}), '
                    f'switch to fleet {chosen} (emotion {chosen_value})'
                )
            return True

        # All fleets in rotation would fall below the limit. Choose the fleet
        # that recovers earliest and let ALAS's native check_reduce delay the
        # task until that time.
        best_slot = current_slot
        best_value = fleet.current
        best_recover = None
        for slot in slots:
            if slot == current_slot:
                value = fleet.current
            else:
                value = self._saved_value(state, fleet, slot, now_ts)
                if value is None:
                    value = self._default_value(fleet)
            short = fleet.limit + expected - value
            recover_count = (short + fleet.speed - 1) // fleet.speed if short > 0 else 0
            recovered_ts = (int(now_ts) // 360 + recover_count + 1) * 360
            if best_recover is None or recovered_ts < best_recover:
                best_slot = slot
                best_value = value
                best_recover = recovered_ts

        if best_slot != current_slot:
            self._switch(role, fleet, state, current_slot, best_slot, best_value, now)
            state['pending_exit'] = True
            logger.info(
                f'[FleetRotation] All fleets below limit, switch to fleet {best_slot} '
                f'which recovers earliest, then wait for emotion recovery'
            )
        else:
            logger.info(
                f'[FleetRotation] All fleets below limit, wait for fleet {current_slot} '
                f'emotion recovery'
            )
        persist()
        return False
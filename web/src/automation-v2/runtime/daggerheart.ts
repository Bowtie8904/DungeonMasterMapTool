// The runtime's only imports from daggerheart/: the persisted-state limits and types of `automationState` and the shared
// player-visible texts. Every other runtime module reads them from here, so the engine's dependency on the rules module
// stays in one place.

export { isLocalId, MAX_ENTITY_STATS, MAX_STATE_ITEMS, MAX_STATE_SOURCES, MAX_STATE_STRING, type EntityState, type SourceKind,
  type SourceState, type StateValue } from '../../daggerheart/automation-state';
export { pluralName, trackNoun } from '../../daggerheart/texts';
export { sharedPlural, sharedText } from '../../daggerheart/text-catalog';

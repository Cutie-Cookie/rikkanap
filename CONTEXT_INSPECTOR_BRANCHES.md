# Context Inspector branch notes

This feature intentionally has two branches because the original comparison experiment and the replacement inspector have different purposes.

## `feature/context-inspector` — original comparison experiment

This branch preserves the earlier implementation that compared two captured provider-request snapshots. It attempted to explain matching prefixes, edited messages, and changing assistant turns.

That comparison UI is confusing and is not a priority. It may receive fixes in future feature updates, but it is not promised ongoing maintenance. Keep the branch as a reference/history of the experiment; do not assume it is the active direction.

## `feature/context-inspector-search` — active direction

This branch is based on `feature/context-inspector` and replaces the comparison behavior with a straightforward message inspector:

- Show the latest captured app-level request messages.
- Do not compare snapshots or label messages as changed/unchanged.
- Do not show green/red comparison styling, diff markers, or matching-message counts.
- Provide a text search field above the message list.
- Show matching messages as result cards directly below the search field, with the speaker, message number, and a short highlighted excerpt.
- Selecting a result scrolls to and briefly highlights the corresponding full message.

The inspector still shows the app-level message list prepared for the provider; provider adapters may transform it before the final network request. Captures remain in-memory and are cleared when the app process ends.

## Branch relationship

The search branch is deliberately a child of the comparison branch so the history and rationale remain traceable. Keep both branches separate until the new inspector is built and tested. Do not merge either branch into `master` without approval.

<script>
  import MultipleChoicePlayer from './MultipleChoicePlayer.svelte';
  import PairingPlayer from './PairingPlayer.svelte';
  import ConnectionPlayer from './ConnectionPlayer.svelte';
  import OrderingPlayer from './OrderingPlayer.svelte';
  import { connectionFieldChoices, connectionRuleLabels, isConnectivity, usesConnectionFields } from './connectionModes.js';

  let { quiz, game, fields = [], nextNode, replay, leave, finish = null } = $props();
  const connections = $derived.by(() => {
    if (!usesConnectionFields(quiz.mode)) return [];
    const labels = new Map(connectionFieldChoices(fields).map(field => [field.name, field.label]));
    return [
      ...(quiz.connectionFields ?? []).map(field => ({ field, mode: connectionRuleLabels.RELATION })),
      ...(quiz.sharedValueFields ?? []).map(field => ({ field, mode: connectionRuleLabels.SHARED_VALUE }))
    ].map(({ field, mode }) => ({ label: labels.get(field) ?? field, mode }));
  });
</script>

<div class="player">
  <button class="quit" type="button" onclick={leave}>Quit quiz</button>
  <h1>{quiz.name || 'Quiz preview'}</h1>
  {#if quiz.description}<p class="description">{quiz.description}</p>{/if}
  {#if connections.length}
    <section class="connections" aria-label="Connection fields">
      <h2>Connection fields</h2>
      <dl>
        {#each connections as connection}
          <div><dt>{connection.label}</dt><dd>{connection.mode}</dd></div>
        {/each}
      </dl>
    </section>
  {/if}
  {#key game}
    {#if quiz.mode === 'PAIRS'}
      <PairingPlayer {game} {replay} {leave} {finish} />
    {:else if quiz.mode === 'ORDERING'}
      <OrderingPlayer {game} {replay} {leave} {finish} />
    {:else if usesConnectionFields(quiz.mode)}
      <ConnectionPlayer {game} {replay} {leave} {finish} yesNo={isConnectivity(quiz.mode)}
        moveMode={quiz.moveMode ?? 'FREE'} {nextNode} />
    {:else}
      <MultipleChoicePlayer {game} {replay} {leave} {finish} mode={quiz.mode} />
    {/if}
  {/key}
</div>

<style>
  .player { width: 100%; min-width: 0; display: grid; justify-items: center; }
  .quit { justify-self: start; color: var(--accent); padding: 6px 10px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  h1 { margin: 18px 0 8px; font-size: 1.45rem; text-align: center; overflow-wrap: anywhere; }
  .description { margin: 0 0 8px; color: var(--muted); text-align: center; white-space: pre-wrap; overflow-wrap: anywhere; }
  .connections { width: auto; max-width: 100%; }
  .connections h2 { margin: 4px 0; font-size: 0.9rem; }
  dl { display: flex; flex-wrap: wrap; gap: 6px 16px; margin: 0; }
  dl div { display: flex; align-items: baseline; flex-wrap: wrap; gap: 2px 6px; }
  dd { margin: 0; color: var(--muted); }
</style>

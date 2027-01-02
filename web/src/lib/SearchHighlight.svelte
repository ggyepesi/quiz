<script>
  let { text = '', pattern = null } = $props();
</script>

{#if pattern && text}
  {#each text.split(pattern) as part, index}
    {#if index % 2}<mark>{part}</mark>{:else}{part}{/if}
  {/each}
{:else}
  {text}
{/if}

<style>
  mark { color: inherit; background: #ffe189; border-radius: 2px; }
</style>

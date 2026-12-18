export const isConnectivity = (mode) => mode === 'CONNECTIVITY';
export const usesConnectionFields = (mode) => mode === 'SIX_DEGREES' || isConnectivity(mode);
export const connectionRuleLabels = { RELATION: 'Direct link', SHARED_VALUE: 'Shared value' };
export const connectionFieldChoices = (fields) => (fields ?? [])
  .flatMap((field) => [field, ...(field.nestedConnections ?? [])])
  .filter((field) => field.connection || field.sharedValueConnection);

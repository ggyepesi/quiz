export const isConnectivity = (mode) => mode === 'CONNECTIVITY';
export const usesConnectionFields = (mode) => mode === 'SIX_DEGREES' || isConnectivity(mode);

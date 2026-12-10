// Preserve existing budgets until timing data supports changing a specific phase.
export function browserTimeouts(env=process.env) {
 const read=(name,fallback)=>{
  if(env[name]===undefined)return fallback;
  if(!/^[1-9]\d*$/.test(env[name]) || !Number.isSafeInteger(Number(env[name])))throw new Error(`${name} must be a positive integer in milliseconds`);
  return Number(env[name]);
 };
 return {test:read('QREVY_TEST_TIMEOUT_MS',120000),navigation:read('QREVY_NAVIGATION_TIMEOUT_MS',120000),
  action:read('QREVY_ACTION_TIMEOUT_MS',20000),expect:read('QREVY_EXPECT_TIMEOUT_MS',20000),
  server:read('QREVY_SERVER_TIMEOUT_MS',30000)};
}

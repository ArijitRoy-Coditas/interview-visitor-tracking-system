import * as L from './lib.mjs';
const g = new L.Client(); await g.login('guard@example.com', 'Demo-Pass-12345');
const list = (await g.get('/api/guard/interviews')).data;
for (const c of list) await g.post(`/api/interviews/${c.id}/exit`, {});
console.log('cleared', list.length);

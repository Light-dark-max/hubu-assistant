const assert = require('node:assert/strict');
const S = require('../app/src/main/assets/www/schedule.js');
const f = require('./course-preview-cases.json');
const key = d => [d.getFullYear(),d.getMonth()+1,d.getDate()].map(n=>String(n).padStart(2,'0')).join('-');
for (const c of f.cases) {
  const view = S.displayDay(c.empty?[]:f.courses,c.termStart??f.termStart,f.slots,new Date(c.at));
  assert.deepEqual([key(view.date),view.week,view.courses.map(row=>row.name),view.tomorrow,view.incomplete,view.nextChange],
    [c.date,c.week,c.courses,c.tomorrow,c.incomplete,+new Date(c.next)],c.at+' '+JSON.stringify(c.courses));
}
const now = new Date('2026-11-22T20:00:00');
const changed = S.editCourses(f.courses,{index:1,original:f.courses[1],scope:'week',week:11,remove:true});
assert.equal(S.displayDay(f.courses,f.termStart,f.slots,now).nextChange,+new Date('2026-11-22T21:35:00'));
assert.equal(S.displayDay(changed,f.termStart,f.slots,now).tomorrow,true);
const broken = f.slots.map(s=>({...s,end:'25:00'}));
assert.equal(S.displayDay(f.courses,f.termStart,broken,now).incomplete,true);
console.log('Course preview: shared fixtures, midnight, week rollover, missing times and timetable edits passed');

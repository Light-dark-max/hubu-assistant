(function(root){
  'use strict';
  function parseDate(value) { if(!/^\d{4}-\d{2}-\d{2}$/.test(value||''))return null;var p=value.split('-').map(Number),d=new Date(p[0],p[1]-1,p[2]);return d.getFullYear()===p[0]&&d.getMonth()===p[1]-1&&d.getDate()===p[2]?d:null; }
  function dayNumber(d){return Date.UTC(d.getFullYear(),d.getMonth(),d.getDate())/86400000;}
  function currentWeek(start,date){var first=parseDate(start);if(!first||first.getDay()!==1)return 0;var days=dayNumber(date||new Date())-dayNumber(first);return days<0?-1:Math.floor(days/7)+1;}
  function inWeek(rule,week){if(week<1)return false;if(/单/.test(rule)&&week%2===0||/双/.test(rule)&&week%2===1)return false;var re=/(\d+)(?:\s*[-－—~至]\s*(\d+))?/g,m;while((m=re.exec(rule||''))){if(week>=+m[1]&&week<=+(m[2]||m[1]))return true;}return false;}
  function sections(c){return (String(c.sections||'').match(/\d+/g)||[]).map(Number);}
  function today(courses,start,date){date=date||new Date();var w=currentWeek(start,date),day=date.getDay()||7;return (courses||[]).filter(function(c){return c&&+c.weekday===day&&inWeek(c.weeks,w)}).sort(function(a,b){return (sections(a)[0]||0)-(sections(b)[0]||0)});}
  function minute(value){return /^(?:[01][0-9]|2[0-3]):[0-5][0-9]$/.test(value)?+value.slice(0,2)*60 + +value.slice(3):-1;}
  function time(c,slots,end){
    var ns=sections(c),target=ns[end?ns.length-1:0];
    for(var i=0;target>0&&i<(slots||[]).length;i++){
      var s=slots[i];if(!s)continue;
      var list=s.sections||[],value=s[end?'end':'start'];
      if(+list[end?list.length-1:0]===target&&minute(value)>=0)return value;
    }
    return target?'第'+target+'节':'时间未提供';
  }
  function atMinute(date,value){var d=new Date(date);d.setHours(Math.floor(value/60),value%60,0,0);return d.getTime();}
  function displayDay(timetable,start,slots,now){
    var next=new Date(now);next.setDate(next.getDate()+1);
    var week=currentWeek(start,now),nextWeek=currentWeek(start,next),courses=today(timetable,start,now);
    var tomorrow=false,incomplete=false,nextChange=atMinute(next,0);
    if((timetable||[]).length&&week!==0){
      if(week<0)tomorrow=nextWeek===1;
      else if(!courses.length)tomorrow=true;
      else {
        var lastEnd=-Infinity;
        courses.forEach(function(c){
          var end=minute(time(c,slots,true)),begin=minute(time(c,slots,false));
          if(end<0||begin>=end)incomplete=true;
          else lastEnd=Math.max(lastEnd,atMinute(now,end));
        });
        if(!incomplete){
          tomorrow=now.getTime()>=lastEnd;
          if(!tomorrow)nextChange=Math.min(nextChange,lastEnd);
        }
      }
    }
    return {date:tomorrow?next:now,week:tomorrow?nextWeek:week,courses:tomorrow?today(timetable,start,next):courses,tomorrow:tomorrow,incomplete:incomplete,nextChange:nextChange};
  }
  function weeks(rule){var normalized=String(rule||'').replace(/\s/g,'').replace(/[，、]/g,',').replace(/[－—~至]/g,'-').replace(/\((单|双)周\)/g,'$1周').replace(/（(单|双)周）/g,'$1周');if(!/^\d+(?:-\d+)?(?:,\d+(?:-\d+)?)*(?:单周|双周)?$/.test(normalized))throw new Error('周次格式不正确，例如 1-16 或 1-8,10-16');var parity=/单周$/.test(normalized)?1:/双周$/.test(normalized)?0:null,parts=normalized.replace(/(?:单|双)周$/,'').split(','),out=[];parts.forEach(function(part){var ends=part.split('-').map(Number),first=ends[0],last=ends.length===2?ends[1]:first;if(first<1||last>30||first>last)throw new Error('周次必须在 1–30 之间，起始周不能大于结束周');for(var n=first;n<=last;n++)if((parity===null||n%2===parity)&&out.indexOf(n)<0)out.push(n);});out.sort(function(a,b){return a-b});if(!out.length)throw new Error('所选周次没有上课周');return out;}
  function canonicalWeeks(list){var result=[],start,last;list.forEach(function(n){if(start==null){start=last=n;}else if(n===last+1){last=n;}else{result.push(start===last?String(start):start+'-'+last);start=last=n;}});if(start!=null)result.push(start===last?String(start):start+'-'+last);return result.join(',');}
  function weekPattern(rule){var list=weeks(rule),plain=String(rule).replace(/\s/g,''),suffix=plain.match(/[（(]?([单双])周[）)]?$/);if(suffix)return {weeks:plain.slice(0,suffix.index),pattern:suffix[1]==='单'?'odd':'even'};if(list.length>1&&list.every(function(n,i){return i===0||n===list[i-1]+2}))return {weeks:list[0]+'-'+list[list.length-1],pattern:list[0]%2?'odd':'even'};return {weeks:rule,pattern:'all'};}
  function applyWeekPattern(rule,pattern){if(['all','odd','even'].indexOf(pattern)<0)throw new Error('请选择每周、单周或双周');var list=weeks(rule).filter(function(n){return pattern==='all'||n%2===(pattern==='odd'?1:0)});if(!list.length)throw new Error('所选周次没有上课周，请调整周次或单双周');return canonicalWeeks(list);}
  function cleanCourse(c){var name=String(c.name||'').trim(),teacher=String(c.teacher||'').trim(),room=String(c.room||'').trim(),weekday=Number(c.weekday),ns=sections(c);if(!name||name.length>100||teacher.length>100||room.length>100)throw new Error('请填写课程名，课程名、教师和教室最多 100 字');if(!Number.isInteger(weekday)||weekday<1||weekday>7)throw new Error('请选择星期');if(!ns.length||ns.length>16||ns.some(function(n,i){return n<1||n>16||(i>0&&n!==ns[i-1]+1)}))throw new Error('节次必须连续，范围为 1–16 节');var rule=canonicalWeeks(weeks(c.weeks)),color=String(c.color||'');if(!/^#[0-9a-f]{6}$/i.test(color))throw new Error('请选择课程颜色');var sectionText=ns.map(function(n){return String(n).padStart(2,'0')}).join('-');return {name:name,teacher:teacher,room:room,weekday:weekday,sections:sectionText,weeks:rule,schedule:rule+'(周)['+sectionText+'节]',color:color.toLowerCase(),edited:true};}
  function editCourses(courses,edit){var next=courses.map(function(c){return Object.assign({},c)}),index=edit.index,existing=index>=0?next[index]:null;if(index>=0&&(!existing||JSON.stringify(existing)!==JSON.stringify(edit.original)))throw new Error('课表已有变化，请关闭编辑后重试');if(index< -1||index>=next.length)throw new Error('课程不存在');if(edit.scope!=='all'&&edit.scope!=='week')throw new Error('请选择修改范围');if(index===-1&&edit.remove)throw new Error('课程不存在');var course=edit.remove?null:cleanCourse(edit.course);if(edit.scope==='week'){if(!Number.isInteger(edit.week)||edit.week<1||edit.week>30)throw new Error('请选择当前周');if(existing&&!inWeek(existing.weeks,edit.week))throw new Error('该课程在所选周没有安排');if(course)course=cleanCourse(Object.assign({},course,{weeks:String(edit.week)}));if(existing){var remaining=[];for(var w=1;w<=30;w++)if(w!==edit.week&&inWeek(existing.weeks,w))remaining.push(w);if(remaining.length){next[index].weeks=canonicalWeeks(remaining);next[index].schedule=next[index].weeks+'(周)['+existing.sections+'节]';}else next.splice(index,1);}if(course)next.push(course);}else if(index===-1){next.push(course);}else if(edit.remove){next.splice(index,1);}else next[index]=course;if(next.length>500)throw new Error('课程安排不能超过 500 条');return next;}
  var defaultColors=['#bd76b2','#4cabc7','#cd9b3f','#b7a346','#d28d73','#ab75c3'];
  function courseColor(c){if(/^#[0-9a-f]{6}$/i.test(c.color||''))return c.color.toLowerCase();var hash=0,name=c.name||'';for(var i=0;i<name.length;i++)hash=(hash*31+name.charCodeAt(i))|0;return defaultColors[(hash>>>0)%defaultColors.length];}
  function colorStyle(color){var rgb=[1,3,5].map(function(i){return parseInt(color.slice(i,i+2),16)}),background='#'+rgb.map(function(n){return Math.round(n*.16+255*.84).toString(16).padStart(2,'0')}).join(''),foreground='#'+rgb.map(function(n){return Math.round(n*.44).toString(16).padStart(2,'0')}).join('');return {background:background,foreground:foreground};}
  var api={parseDate:parseDate,currentWeek:currentWeek,inWeek:inWeek,sections:sections,today:today,time:time,displayDay:displayDay,weeks:weeks,canonicalWeeks:canonicalWeeks,weekPattern:weekPattern,applyWeekPattern:applyWeekPattern,cleanCourse:cleanCourse,editCourses:editCourses,courseColor:courseColor,colorStyle:colorStyle};
  if(typeof module!=='undefined'&&module.exports)module.exports=api;else root.Schedule=api;
})(typeof window!=='undefined'?window:this);

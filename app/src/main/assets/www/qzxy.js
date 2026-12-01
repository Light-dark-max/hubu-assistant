(function(){
  'use strict';
  var get = function(id){ return document.getElementById('qzxy-'+id); };
  var native = !!window.EnergyApp, model = {};
  function send(action, value){
    if(native) window.EnergyApp.action('qzxy'+action, value == null ? '' : value);
  }
  function element(tag, text){
    var node=document.createElement(tag);
    if(text) node.textContent=text;
    return node;
  }
  function monthSamples(){
    var d=new Date();
    return [0,1,2].map(function(i){
      var m=new Date(d.getFullYear(),d.getMonth()-i,1);
      return m.getFullYear()+'-'+('0'+(m.getMonth()+1)).slice(-2);
    });
  }
  function example(month){
    var months=monthSamples();
    receive({mode:'demo',ready:true,connected:true,balance:'12.35',months:months,month:month||months[0],
      rows:!month||month===months[0]?[{name:'热水器 · 示例宿舍',date:months[0]+'-01 20:08',amount:'0.85'}]:[]});
  }
  function isModeStart(action){return action==='washerStart'||action==='hairStart';}
  function showModeSelection(){
    var selection=get('mode').value, device=model.device||{}, summary=get('mode-summary');
    var chosen=(device.modes||[]).find(function(choice){return choice.id===selection;});
    var hair=device.action==='hairStart';
    var label=hair?'本次吹风':device.washDry||chosen&&chosen.includesDrying?'本次所选程序':'本次洗衣';
    summary.textContent=chosen?label+'：'+chosen.name+'，¥ '+chosen.price+(chosen.minutes?'，约 '+chosen.minutes+' 分钟':'')+'。':'';
    summary.hidden=!chosen;
    if(isModeStart(device.action)){
      get('device-action').disabled=!!model.busy||!chosen;
      get('device-action').textContent=hair?'确认启动吹风':device.washDry||chosen&&chosen.includesDrying?'确认启动所选程序':'确认启动洗衣';
    }
  }
  function receive(value){
    model=value;
    var demo=value.mode==='demo', connected=!!value.connected;
    get('preview').hidden=!!value.ready||native;
    get('login').hidden=demo||connected||!native||!value.ready;
    get('account').hidden=!connected;
    get('account-details').hidden=!connected;
    get('official').hidden=!native;
    var message=value.message||(demo?'示例模式 · 以下金额和账单为虚构数据。':!value.ready&&native?'正在读取趣智校园登录状态…':'');
    get('message').textContent=message;
    get('message').hidden=!message;
    get('form').setAttribute('aria-busy',String(!!value.busy));
    ['phone','password','submit','refresh','logout','month','scan'].forEach(function(id){get(id).disabled=!!value.busy;});
    get('submit').textContent=value.busy?'正在登录…':'登录';
    get('actions').hidden=demo;
    get('scan-card').hidden=!!value.device && !value.canScan;
    get('scan').disabled=native && !demo && value.canScan===false;
    get('scan').classList.toggle('primary-button',!value.device || !value.device.action);
    get('scan').classList.toggle('secondary-button',!!(value.device && value.device.action));
    get('device').hidden=!value.device;
    get('device-name').textContent=value.device?value.device.name:'';
    get('device-type').textContent=value.device&&value.device.type||'';
    get('device-type').hidden=!get('device-type').textContent;
    get('device-status').textContent=value.device?value.device.status:'';
    var control=value.device&&value.device.action;
    var mode=get('mode'), oldSelection=mode.value, modes=value.device&&value.device.modes||[];
    var canDry=!!(value.device&&value.device.washDry)||modes.some(function(choice){return choice.includesDrying;});
    var modeTitle=control==='hairStart'?'吹风套餐':canDry?'洗烘模式':'洗衣模式';
    get('mode-title').textContent=modeTitle;
    mode.textContent='';
    if(isModeStart(control)){
      var placeholder=element('option','请选择'+modeTitle);
      placeholder.value=''; placeholder.disabled=true; placeholder.selected=true;
      mode.appendChild(placeholder);
      modes.forEach(function(choice){
        var option=element('option',choice.name+' · ¥ '+choice.price+(choice.minutes?' · '+choice.minutes+' 分钟':''));
        option.value=choice.id; mode.appendChild(option);
      });
      if(modes.some(function(choice){return choice.id===oldSelection;})) mode.value=oldSelection;
    }
    get('mode-label').hidden=!isModeStart(control);
    mode.disabled=!!value.busy;
    get('device-official').hidden=!(value.device&&value.device.needsOfficial);
    get('device-dryer-code').hidden=!(value.device&&value.device.hairDryer);
    get('device-dryer-code').disabled=!!value.busy;
    var previewLabel=value.device&&value.device.modePreviewLabel, previewList=get('mode-preview-list'), previewMessage=get('mode-preview-message');
    get('preview-modes').hidden=!previewLabel;
    get('preview-modes').textContent=previewLabel||'检查套餐';
    get('preview-modes').disabled=!!value.busy;
    previewMessage.textContent=previewLabel?value.device.modePreviewMessage||'':'';
    previewMessage.hidden=!previewMessage.textContent;
    previewList.textContent='';
    if(previewLabel)(value.device.previewModes||[]).forEach(function(choice){
      var item=element('li'), detail=element('div',choice.name);
      if(choice.minutes)detail.appendChild(element('small',choice.minutes+' 分钟'));
      item.appendChild(detail);
      item.appendChild(element('strong','¥ '+choice.price));
      previewList.appendChild(item);
    });
    previewList.hidden=!previewList.children.length;
    get('dryer-code').hidden=demo||!native||!connected;
    get('dryer-code').disabled=!!value.busy;
    get('resolve-washer').hidden=!(value.device&&value.device.washerUncertain);
    get('resolve-hair').hidden=!(value.device&&value.device.hairUncertain);
    get('hair-refresh').hidden=!(value.device&&value.device.hairRefresh);
    get('hair-refresh').disabled=!!value.busy;
    get('device-action').hidden=!control;
    get('device-action').disabled=!!value.busy||isModeStart(control)&&!mode.value;
    var drinking=value.device&&value.device.drinking;
    get('device-action').textContent=control==='hairStop'?'结束吹风':control==='start'?(drinking?'确认开始接水':'确认开启用水'):
      control==='stop'?(drinking?'结束接水':'结束用水'):control==='check'?'核对设备状态':'';
    showModeSelection();
    get('account-label').textContent=demo?'虚构示例':value.phone||'';
    get('balance').textContent=value.balance?'¥ '+value.balance:'—';
    var select=get('month');
    select.textContent='';
    (value.months||[]).forEach(function(month){var option=element('option',month.replace('-', ' 年 ')+' 月');option.value=month;select.appendChild(option);});
    select.value=value.month||'';
    var list=get('bill-list');
    list.textContent='';
    (value.rows||[]).forEach(function(row){
      var item=element('li'), detail=element('div',row.name);
      if(row.date) detail.appendChild(element('small',row.date));
      item.appendChild(detail);
      item.appendChild(element('strong',row.amount?'¥ '+row.amount:'金额未提供'));
      list.appendChild(item);
    });
    get('bill-empty').textContent=value.rows?(value.rows.length?'':'该月暂无用水消费。'):
      value.busy?'正在查询该月账单…':'该月账单暂未获取，可手动刷新。';
    get('bill-empty').hidden=!!(value.rows && value.rows.length);
  }
  get('form').onsubmit=function(e){
    e.preventDefault();
    if(!native||model.mode==='demo'||model.busy)return;
    var data={phone:get('phone').value,password:get('password').value};
    get('password').value='';
    send('Login',JSON.stringify(data));
  };
  get('example').onclick=function(){example();};
  get('official').onclick=function(){send('Official');};
  get('device-official').onclick=function(){send('Official');};
  get('dryer-code').onclick=function(){if(model.connected&&!model.busy&&model.mode!=='demo')send('DryerCode','account');};
  get('device-dryer-code').onclick=function(){if(model.device&&model.device.hairDryer&&!model.busy)send('DryerCode','device');};
  get('preview-modes').onclick=function(){if(model.device&&model.device.modePreviewLabel&&!model.busy)send('PreviewModes');};
  get('resolve-washer').onclick=function(){if(model.device&&model.device.washerUncertain&&!model.busy)send('ResolveWasher');};
  get('resolve-hair').onclick=function(){if(model.device&&model.device.hairUncertain&&!model.busy)send('ResolveHair');};
  get('hair-refresh').onclick=function(){if(model.device&&model.device.hairRefresh&&!model.busy)send('DeviceAction','check');};
  get('refresh').onclick=function(){send('Query',get('month').value);};
  get('month').onchange=function(){if(model.mode==='demo')example(this.value);else send('Query',this.value);};
  get('logout').onclick=function(){get('form').reset();send('Logout');};
  get('scan').onclick=function(){
    if(model.mode==='demo'||!native){
      example();
      get('message').textContent='扫码可在安卓版中使用；示例不会连接或开启设备。';
      return;
    }
    send('Scan');
  };
  get('mode').onchange=showModeSelection;
  get('device-action').onclick=function(){
    if(!model.device||!model.device.action||model.busy)return;
    if(isModeStart(model.device.action)){
      var selection=get('mode').value;
      if(selection)send('DeviceAction',selection);
    }else send('DeviceAction',model.device.action);
  };
  window.QzxyPage={
    receive:function(value){if(value.mode==='demo')example();else receive(value);},
    enter:function(demo){if(demo)example();else receive({});send('Show');},
    exit:function(){get('form').reset();receive({});send('Hide');},
    back:function(){window.openPage('home');}
  };
})();

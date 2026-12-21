const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const install = require('../www/OfflineMaps');
const styles = ['one', 'two', 'three'].map(id => ({ id, url: 'mapbox://styles/account/' + id }));
const polygon = {type:'Polygon',coordinates:[[[0,0],[4,0],[4,4],[0,4],[0,0]]]};
const publicMarker = { Id: 'm1', Latitude:1, Longitude:1, CategoryId: 'water', ImageUrl: 'https://example.com/a.png' };

async function setup(prepare = async () => 'available') {
  const calls = [], events = [], regions = new Map(), images = new Map(), refs = new Map();
  let progress, blocked, rejectImage;
  const snapshots = new Map();
  const cache = {
    read: async (table, keys) => keys.map(k => (table === 'regions' ? refs : table === 'snapshots' ? snapshots : images).get(k)),
    save: async (id, values, snapshot) => {
      if (snapshot) snapshots.set(id,snapshot); else snapshots.delete(id);
      if (!values) { refs.delete(id); return; }
      refs.set(id, Array.from(values.keys()));
      for (const [url, png] of values) images.set(url, { png, owners: [id] });
    }
  };
  const api = {
    onOfflineDownloadProgress: fn => { progress = fn; },
    getOfflineRegionIds: async () => ({ regions: Array.from(regions.values()) }),
    downloadOfflineRegion: async opts => {
      calls.push(opts);
      opts.styleUrls.forEach((styleUrl,i) => {
        for (const percent of [0,100]) progress({phase:'style',percent,styleIndex:i+1,styleCount:3,styleUrl});
      });
      for (const percent of [0,100]) progress({phase:'tiles',percent});
      const row = { polygon:opts.polygon || polygon, regionId: opts.regionId, markedComplete: true, complete: true,
        sizeBytes: 1048576, styleUrls: opts.styleUrls };
      regions.set(row.regionId, row);
      return row;
    },
    initializeOffline: async options => { calls.push(options); },
    deleteOfflineRegion: async o => {regions.delete(o.regionId);},
    cancelOfflineDownload: async () => ({cancelled:false}),
    setMapStyle: async () => {},
    loadMarkers: async list => calls.push(list),
    removeMarker: async id => calls.push(id),
    setLayerVisibility: async opts => {
      if (blocked === opts.layerId) throw 'MAPBOX_LAYER_NOT_FOUND';
      calls.push(opts);
    },
    setLayerGroupVisibility: async opts => {
      if (blocked === opts.groupId) throw 'MAPBOX_GROUP_PARTIAL_FAILURE';
      calls.push(opts);
    },
    getLayersByGroup: async () => ({totalLayers:0}),
    estimateOfflineRegionSize: async () => ({estimatedBytes:1048576})
  };
  const configure = install(api, async (action, [opts]) => {
    if (action === 'prepareOfflineStyle') return prepare(opts.url);
    if (action === 'hideOfflineMarkers') return calls.push(...opts.ids);
    if (action === 'offlineStyleReady') return { ready: opts.url !== blocked };
    assert.equal(action, 'offlineMarkerThumbnail');
    calls.push(opts.url);
    if (blocked === 'image') return new Promise((_, reject) => { rejectImage = reject; });
    return {png:'abcd'};
  }, () => 0, () => rejectImage('MAPBOX_DOWNLOAD_CANCELLED'), cache);
  await configure({styles});
  api.onOfflineDownloadProgress(p => events.push(p));
  return {api, calls, events, configure, block: value => { blocked = value; }};
}

test('bounds uses the existing rectangle action and preserves exact polygon', async () => {
  const geometry = {bounds:{west:3}, polygon:{coordinates:[[1]]}, center:{longitude:4}};
  const context = { module:{}, require: () => (ok, fail, service, action) => {
    assert.equal(action, 'estimateOfflineRegionSizeForRect'); ok(geometry);
  }};
  vm.runInNewContext(fs.readFileSync('www/MapboxPlugin.js','utf8'), context);
  const api = context.module.exports;
  const result = await api.getSelectedAreaBounds({x:0,y:0,width:10,height:15});
  assert.equal(result.polygon, geometry.polygon);
  await assert.rejects(api.getSelectedAreaBounds({width:0}), e => e === 'MAPBOX_INVALID_OFFLINE_RECT');
});

test('three distinct styles, requested style first and calibrated estimates', async () => {
  const {api, calls, configure} = await setup();
  await assert.rejects(configure({styles: [styles[0],styles[0],styles[2]]}));
  await api.downloadOfflineRegion({ regionId:'r', styleUrl:styles[1].url });
  assert.deepEqual(calls[0].styleUrls, [styles[1].url,styles[0].url,styles[2].url]);
  assert.equal((await api.estimateOfflineRegionSize({})).estimatedMB, 3);
  assert.equal((await api.estimateOfflineRegionSize({bytesPerTile:100})).estimatedMB, 1);
});

test('progress waits for persistence, deduplicates, excludes private markers and reuses images', async () => {
  const {api, calls, events} = await setup();
  const markers = [publicMarker, publicMarker, {...publicMarker,Id:'private',IsPublic:false,ImageUrl:'https://example.com/private'}];
  await api.downloadOfflineRegion({regionId:'a',markers, persist:async () => {
    assert.equal(events.at(-1).overallPercent,99);
  }});
  assert.equal(events.at(-1).overallPercent,100);
  assert.ok(events.every((p,i) => !i || events[i-1].overallPercent <= p.overallPercent));
  const next = await api.downloadOfflineRegion({regionId:'b',markers});
  assert.equal(next.markerImages.reusedImages,1);
  assert.deepEqual(calls.filter(v => typeof v === 'string'), [publicMarker.ImageUrl]);
});

test('missing native style and rejected persistence never report success', async () => {
  const {api, events, block} = await setup();
  block(styles[2].url);
  await assert.rejects(api.downloadOfflineRegion({regionId:'r'}), e => e === 'MAPBOX_OFFLINE_INCOMPLETE');
  assert.equal(events.at(-1).status,'failed');
  block(null);
  await assert.rejects(api.downloadOfflineRegion({regionId:'r', persist:async () => {throw Error();}}));
  assert.ok(events.every(p => p.overallPercent < 100));
});

test('native thumbnail cancellation settles the job and permits retry', async () => {
  const {api, events, block} = await setup();
  block('image');
  const pending = api.downloadOfflineRegion({regionId:'a',markers:[publicMarker]});
  await new Promise(resolve => setImmediate(resolve));
  await assert.rejects(api.downloadOfflineRegion({regionId:'b'}),e => e === 'MAPBOX_DOWNLOAD_IN_PROGRESS');
  assert.equal((await api.cancelOfflineDownload()).cancelled,true);
  await assert.rejects(pending,e => e === 'MAPBOX_DOWNLOAD_CANCELLED');
  assert.equal(events.at(-1).status,'cancelled');
  block(null);
  await api.downloadOfflineRegion({regionId:'b',markers:[]});
  assert.equal(events.at(-1).status,'completed');
});

test('offline markers resolve local data and hidden groups survive style changes', async () => {
  const {api,calls} = await setup();
  await api.downloadOfflineRegion({regionId:'a',markers:[publicMarker]});
  await api.initializeOffline({regionId:'a'});
  await api.loadMarkers([publicMarker]);
  assert.equal(calls.at(-1)[0].ImageBinary,'abcd');
  await api.setMarkerGroupVisibility({groupId:'water',visible:false});
  assert.equal(calls.at(-1),'m1');
  const layer = {layerId:'roads',visible:false};
  await api.setLayerVisibility(layer);
  await api.setMapStyle({styleUrl:styles[2].url});
  assert.deepEqual(calls.slice(-2),[[],layer]);
  await api.setMarkerGroupVisibility({groupId:'water',visible:true});
  assert.equal(calls.at(-1)[0].Id,'m1');
  await assert.rejects(api.setMapStyle({styleUrl:'unconfigured'}));
});

test('candidate JSON is clipped to polygon with holes and counts distinct IDs', async () => {
  const {api} = await setup();
  const area = {type:'Polygon', coordinates:[...polygon.coordinates,[[2,2],[3,2],[3,3],[2,3],[2,2]]]};
  const markers = [publicMarker,publicMarker,{...publicMarker,Id:'outside',Latitude:6},
    {...publicMarker,Id:'hole',Longitude:2.5,Latitude:2.5},{...publicMarker,Id:'edge',Longitude:0}];
  const result = await api.getMarkersInArea({markers:JSON.stringify(markers), polygon:area});
  assert.deepEqual(result.markers.map(m=>m.Id),['m1','edge']);
  assert.deepEqual(result.groups,[{groupId:'water',count:2}]);
  await assert.rejects(api.getMarkersInArea({markers:[{Id:'bad'}],polygon}));
});

test('opens the union of saved coverage and restores overlapping markers once', async () => {
  const {api,calls} = await setup();
  await api.downloadOfflineRegion({regionId:'a',markers:[publicMarker]});
  await api.downloadOfflineRegion({regionId:'b',markers:[publicMarker,{...publicMarker,Id:'b-only'}]});
  await api.initializeOffline({regionId:'a'});
  assert.equal(calls.at(-2).offlineCoverage.length,2);
  assert.deepEqual(calls.at(-1).map(m=>m.Id),['m1','b-only']);
  await api.deleteOfflineRegion({regionId:'b'});
  await api.initializeOffline({regionId:'a'});
  assert.equal(calls.at(-2).offlineCoverage.length,1);
  assert.deepEqual(calls.at(-1).map(m=>m.Id),['m1']);
  await assert.rejects(api.initializeOffline({regionId:'b'}),e=>e==='MAPBOX_OFFLINE_GEOMETRY_MISSING');
});

test('style-only flow skips markers and accounts for each pack before tile verification', async () => {
  const {api,events} = await setup();
  await api.downloadOfflineRegion({regionId:'s'});
  assert.deepEqual(events.filter(e => e.phase==='styles' && e.phasePercent===100)
    .map(e => e.overallPercent), [8,12,15]);
  assert.deepEqual(events.slice(-3).map(e=>e.overallPercent),[98,99,100]);
  assert.ok(!events.some(e=>e.phase.includes('marker')));
});

test('layer and group preferences survive a style that lacks their IDs', async () => {
  const {api,calls,block} = await setup();
  const layer={layerId:'contours',visible:false}, group={groupId:'trails',visible:true};
  await api.setLayerVisibility(layer);
  await api.setLayerGroupVisibility(group);
  block('contours');
  await api.setMapStyle({styleUrl:styles[1].url});
  assert.deepEqual(calls.at(-1),group);
  block('trails');
  await api.setMapStyle({styleUrl:styles[2].url});
  assert.deepEqual(calls.at(-1),layer);
  block(null);
  await api.setMapStyle({styleUrl:styles[0].url});
  assert.deepEqual(calls.slice(-2),[layer,group]);
});

test('startup returns immediately, coalesces repeated configuration and gates region work', async () => {
  const visited = [];
  let resume;
  const {api,configure,calls} = await setup(url => {
    visited.push(url);
    if (visited.length === 1) return new Promise(resolve => { resume = resolve; });
    return visited.length === 2 ? 'downloaded' : 'available';
  });
  const again = await configure({styles});
  assert.equal(again.preparing,true);
  const region = api.downloadOfflineRegion({regionId:'test'});
  assert.equal(calls.length,0);
  resume('available');
  const report = await api.whenOfflineStylesReady();
  assert.deepEqual(visited, styles.map(s => s.url));
  assert.equal(report.alreadyDownloaded,2);
  assert.equal(report.newlyDownloaded,1);
  assert.equal(report.allStylesReady,true);
  await region;
  assert.equal(calls[0].regionId,'test');
});

test('expired fallback and startup errors are reported independently and can retry', async () => {
  let retry = false;
  const {api,configure} = await setup(url => {
    if (!retry && url === styles[0].url) throw 'MAPBOX_STYLE_PACK_DOWNLOAD_FAILED';
    if (!retry && url === styles[1].url) return 'stale';
    return 'available';
  });
  const report = await api.whenOfflineStylesReady();
  assert.equal(report.failedStyles,1);
  assert.equal(report.refreshPending,1);
  assert.equal(report.allStylesReady,false);
  assert.equal(report.styles[0].error,'MAPBOX_STYLE_PACK_DOWNLOAD_FAILED');
  retry = true;
  await configure({styles});
  assert.equal((await api.whenOfflineStylesReady()).alreadyDownloaded,3);
});

test('one configuration call waits for the missing pack and reports reuse', async () => {
  const stored = new Set(styles.slice(0,2).map(s => s.url));
  let resume;
  const {configure} = await setup(async url => {
    if (stored.has(url)) return 'available';
    await new Promise(resolve => { resume = resolve; });
    stored.add(url);
    return 'downloaded';
  });
  const pending = configure({styles, waitForReady:true});
  await new Promise(resolve => setImmediate(resolve));
  resume();
  const result = await pending;
  assert.equal(result.preparing,false);
  assert.equal(result.allStylesReady,true);
  assert.equal(result.alreadyDownloaded,2);
  assert.equal(result.newlyDownloaded,1);
  assert.equal((await configure({styles, waitForReady:true})).newlyDownloaded,0);
});

test('native startup and region downloads reuse complete undated packs', () => {
  const java = fs.readFileSync('src/android/MapboxPluginEntry.java','utf8');
  const swift = fs.readFileSync('src/ios/MapboxPlugin.swift','utf8');
  assert.equal(java.split('pack.getExpires() == null ||').length-1,2);
  assert.equal(swift.split('pack.expires ?? .distantFuture').length-1,2);
  for (const source of [java,swift]) {
    assert.ok(source.includes('prepareOfflineStyle'));
    assert.ok(!source.includes('"style-start"'));
  }
});

test('offline viewport starts below the visible header at native density and respects manual sizing', async () => {
  const header = {getBoundingClientRect: () => ({top:0,bottom:95.5,left:0,right:400,width:400,height:95.5})};
  let sent;
  const context = {module:{}, window:{innerWidth:400,innerHeight:850,devicePixelRatio:3,
    document:{querySelectorAll: selector=>selector==='[data-mapbox-header]' ? [header] : []}},
    require:()=> (ok, fail, service, action, args) => { sent=args[0]; ok({}); }};
  vm.runInNewContext(fs.readFileSync('www/MapboxPlugin.js','utf8'),context);
  await context.module.exports.initializeOffline({regionId:'r'});
  assert.deepEqual([sent.inline,sent.x,sent.y,sent.width,sent.height],[true,0,287,1200,2263]);
  await context.module.exports.initializeOffline({regionId:'r',inline:true,y:45,width:120,height:240});
  assert.deepEqual([sent.y,sent.width,sent.height],[45,120,240]);
});

test('default fill fits portrait corners inside a rotated trapezoid and preserves explicit zoom', async () => {
  const {api,calls} = await setup();
  const ring = [[0,2],[2,1],[1,-2],[-2,0],[0,2]];
  await api.downloadOfflineRegion({regionId:'r', polygon:{type:'Polygon',coordinates:[ring]}});
  await api.initializeOffline({regionId:'r'});
  const opts = calls.at(-1);
  const scale = Math.max(...opts.offlineFitEdges.map(([x,y])=>(400*x+800*y)/2))*1.01;
  const merc = lat => Math.asinh(Math.tan(lat*Math.PI/180))/(2*Math.PI);
  const corners = [];
  for (const dx of [-200,200]) for (const dy of [-400,400]) {
    corners.push({Id:corners.length,Longitude:opts.longitude+360*dx/scale,
      Latitude:Math.atan(Math.sinh((merc(opts.latitude)+dy/scale)*2*Math.PI))*180/Math.PI});
  }
  const inside = await api.getMarkersInArea({markers:corners,polygon:opts.offlineCoverage[0]});
  assert.equal(inside.totalMarkers,4);
  for (const override of [{zoom:13},{fitMode:'contain'}]) {
    await api.initializeOffline({regionId:'r',...override});
    assert.equal(calls.at(-1).offlineFitEdges,undefined);
  }
});

/* 虚拟打印 · LODOP 兼容层
 *
 * 由本机 http://localhost:8000/CLodopfuncs.js 提供。
 * 网页里的 LODOP.* 指令被这里接收、记录日志，并在 PREVIEW/PRINT 时
 * 序列化成页面 HTML 交给 App 预览、保存或打印。
 */
(function () {
  'use strict';

  var ENDPOINT = 'http://localhost:8000';
  var VERSION = '6.6.1.0';
  var DEFAULT_FONT_SIZE = 9;
  var MAX_LOG = 800;

  var logs = [];
  var job = null;
  var jobSeq = 0;

  /* ---------------- 日志与上报 ---------------- */

  function clip(value) {
    try {
      if (value === null || value === undefined) return value;
      if (typeof value === 'string') {
        return value.length > 200 ? value.slice(0, 200) + '…' : value;
      }
      if (typeof value === 'object') return '[object]';
      return value;
    } catch (e) {
      return '?';
    }
  }

  function post(path, text) {
    try {
      var xhr = new XMLHttpRequest();
      xhr.open('POST', ENDPOINT + path, true);
      xhr.setRequestHeader('Content-Type', 'text/plain;charset=UTF-8');
      xhr.send(text);
      return true;
    } catch (e) {
      return false;
    }
  }

  function log(kind, name, args) {
    var entry = { t: Date.now(), kind: kind, name: name };
    if (args !== undefined) entry.args = args;
    logs.push(entry);
    if (logs.length > MAX_LOG) logs.shift();
    post('/lodop/log', JSON.stringify(entry));
  }

  /* ---------------- 任务模型 ---------------- */

  function createJob(name) {
    return {
      name: name || ('LODOP_' + (++jobSeq)),
      created: Date.now(),
      pageW: 210,
      pageH: 297,
      orient: 1,
      items: [],
      pages: [],
      style: {},
      printerIndex: -1,
      copies: 1
    };
  }

  function ensureJob() {
    if (!job) job = createJob(null);
    return job;
  }

  function addItem(kind, top, left, width, height, content, extra) {
    var current = ensureJob();
    var item = {
      kind: kind,
      top: top,
      left: left,
      width: width,
      height: height,
      content: content === undefined ? '' : content,
      style: {}
    };
    if (extra) {
      for (var key in extra) {
        if (Object.prototype.hasOwnProperty.call(extra, key)) item[key] = extra[key];
      }
    }
    current.items.push(item);
    return current.items.length;
  }

  /* ---------------- 单位换算 ---------------- */

  function len(value) {
    if (value === null || value === undefined || value === '') return '0';
    if (typeof value === 'number') return value + 'px';
    var text = String(value).trim();
    if (text === '') return '0';
    if (/^[+-]?(\d+(\.\d+)?|\.\d+)$/.test(text)) return text + 'px';
    // 容忍单位后带多余字符（例如站点实际传入的 "2mmmm"）
    var match = /^([+-]?(?:\d+(?:\.\d+)?|\.\d+))\s*(px|mm|cm|in|pt|pc|em|%)/i.exec(text);
    if (match) return match[1] + match[2].toLowerCase();
    return '0';
  }

  /** 把页面尺寸参数换算成毫米：带单位按单位解析，纯数字按 LODOP 的 0.1mm 处理 */
  function mmValue(value) {
    if (value === null || value === undefined || value === '') return 0;
    if (typeof value === 'number') return value > 0 ? value / 10 : 0;
    var text = String(value).trim().toLowerCase();
    var number = parseFloat(text);
    if (isNaN(number)) return 0;
    if (/mm$/.test(text)) return number;
    if (/cm$/.test(text)) return number * 10;
    if (/in$/.test(text)) return number * 25.4;
    if (/pt$/.test(text)) return number * 25.4 / 72;
    if (/px$/.test(text)) return number * 25.4 / 96;
    return number / 10;
  }

  function esc(text) {
    return String(text === null || text === undefined ? '' : text)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function attr(text) {
    return esc(text).replace(/'/g, '&#39;');
  }

  /* ---------------- 单条内容渲染 ---------------- */

  function styleCss(item) {
    var s = item.style || {};
    var css = '';
    if (s.FontSize !== undefined) {
      var size = parseFloat(s.FontSize);
      css += 'font-size:' + (isNaN(size) ? DEFAULT_FONT_SIZE : size) + 'pt;';
    }
    if (s.FontName) {
      // 注意：style 属性用双引号包裹，字体名必须用单引号，否则声明会被截断
      css += "font-family:'" + String(s.FontName).replace(/['"]/g, '') +
        "','Microsoft YaHei','SimHei',sans-serif;";
    }
    if (Number(s.Bold)) css += 'font-weight:bold;';
    if (Number(s.Italic)) css += 'font-style:italic;';
    if (Number(s.Underline)) css += 'text-decoration:underline;';
    if (s.TextColor) css += 'color:' + s.TextColor + ';';
    if (s.BgColor) css += 'background:' + s.BgColor + ';';
    var align = Number(s.Alignment);
    if (align === 2) css += 'text-align:center;';
    else if (align === 3) css += 'text-align:right;';
    var spacing = parseFloat(s.LineSpacing);
    if (!isNaN(spacing) && spacing > 0) css += 'line-height:' + spacing + 'pt;';
    else if (item.kind === 'text') css += 'line-height:1;';
    return css;
  }

  /** 旋转声明单独处理：LODOP 以打印对象（文本框）左上角为基点，正数为逆时针；CSS 正数为顺时针 */
  function angleCss(item) {
    var angle = parseFloat((item.style || {}).Angle);
    if (!isNaN(angle) && angle !== 0) {
      return 'transform:rotate(' + (-angle) + 'deg);transform-origin:left top;';
    }
    return '';
  }

  function barcodeHtml(type, value) {
    var code = String(value === undefined || value === null ? '' : value);
    var kind = String(type || '').toUpperCase();
    if (kind.indexOf('39') >= 0 || kind === '') {
      var html = code39Html(code);
      if (html) return html;
    }
    var placeholder = '<div style="width:100%;height:100%;border:1px dashed #999;' +
      'display:flex;align-items:center;justify-content:center;font-size:8pt;color:#555;">' +
      esc(kind || 'BARCODE') + ' ' + esc(code) + '</div>';
    return placeholder;
  }

  var C39 = {
    '0': 'nnnwwnwnn', '1': 'wnnwnnnnw', '2': 'nnwwnnnnw', '3': 'wnwwnnnnn', '4': 'nnnwwnnnw',
    '5': 'wnnwwnnnn', '6': 'nnwwwnnnn', '7': 'nnnwnnwnw', '8': 'wnnwnnwnn', '9': 'nnwwnnwnn',
    'A': 'wnnnnwnnw', 'B': 'nnwnnwnnw', 'C': 'wnwnnwnnn', 'D': 'nnnnwwnnw', 'E': 'wnnnwwnnn',
    'F': 'nnwnwwnnn', 'G': 'nnnnnwwnw', 'H': 'wnnnnwwnn', 'I': 'nnwnnwwnn', 'J': 'nnnnwwwnn',
    'K': 'wnnnnnnww', 'L': 'nnwnnnnww', 'M': 'wnwnnnnwn', 'N': 'nnnnwnnww', 'O': 'wnnnwnnwn',
    'P': 'nnwnwnnwn', 'Q': 'nnnnnnwww', 'R': 'wnnnnnwwn', 'S': 'nnwnnnwwn', 'T': 'nnnnwnwwn',
    'U': 'wwnnnnnnw', 'V': 'nwwnnnnnw', 'W': 'wwwnnnnnn', 'X': 'nwnnwnnnw', 'Y': 'wwnnwnnnn',
    'Z': 'nwwnwnnnn', '-': 'nwnnnnwnw', '.': 'wwnnnnwnn', ' ': 'nwwnnnwnn', '$': 'nwnwnwnnn',
    '/': 'nwnwnnnwn', '+': 'nwnnnwnwn', '%': 'nnnwnwnwn', '*': 'nwnnwnwnn'
  };

  function code39Html(text) {
    var value = '*' + String(text || '').toUpperCase() + '*';
    for (var i = 0; i < value.length; i++) {
      if (!C39[value.charAt(i)]) return '';
    }
    var bars = '';
    for (var k = 0; k < value.length; k++) {
      var pattern = C39[value.charAt(k)];
      for (var j = 0; j < 9; j++) {
        var wide = pattern.charAt(j) === 'w';
        var weight = wide ? 3 : 1;
        var background = (j % 2 === 0) ? '#000' : '#fff';
        bars += '<span style="flex:' + weight + ' 1 0;background:' + background + ';"></span>';
      }
      bars += '<span style="flex:1 1 0;background:#fff;"></span>';
    }
    return '<div style="display:flex;width:100%;height:100%;align-items:stretch;">' + bars + '</div>';
  }

  function lineCss(top1, left1, top2, left2, lineWidth, color) {
    var width = parseFloat(lineWidth);
    if (isNaN(width) || width <= 0) width = 1;
    var x1 = toPx(left1), y1 = toPx(top1), x2 = toPx(left2), y2 = toPx(top2);
    var dx = x2 - x1, dy = y2 - y1;
    var length = Math.sqrt(dx * dx + dy * dy);
    var angle = Math.atan2(dy, dx) * 180 / Math.PI;
    return 'position:absolute;left:' + x1 + 'px;top:' + (y1 - width / 2) + 'px;width:' + length +
      'px;height:' + width + 'px;background:' + (color || '#000') +
      ';transform:rotate(' + angle + 'deg);transform-origin:0 50%;';
  }

  function toPx(value) {
    if (value === null || value === undefined || value === '') return 0;
    if (typeof value === 'number') return value;
    var text = String(value).trim();
    if (text === '') return 0;
    if (/^[+-]?(\d+(\.\d+)?|\.\d+)$/.test(text)) return parseFloat(text);
    if (/mm$/i.test(text)) return parseFloat(text) * 96 / 25.4;
    if (/cm$/i.test(text)) return parseFloat(text) * 960 / 25.4;
    if (/in$/i.test(text)) return parseFloat(text) * 96;
    if (/pt$/i.test(text)) return parseFloat(text) * 96 / 72;
    if (/px$/i.test(text)) return parseFloat(text);
    return 0;
  }

  function imageSrc(raw) {
    var text = String(raw === undefined || raw === null ? '' : raw).trim();
    if (!text) return '';
    if (/^data:/i.test(text)) return text;
    if (/^(https?:)?\/\//i.test(text)) return text;
    if (/^[A-Za-z]:\\/.test(text) || text.charAt(0) === '/') return '';
    if (/^[A-Za-z0-9+\/=\s]+$/.test(text) && text.length > 64) {
      return 'data:image/png;base64,' + text.replace(/\s+/g, '');
    }
    return text;
  }

  function renderItem(item) {
    var pos = 'position:absolute;left:' + len(item.left) + ';top:' + len(item.top) +
      ';width:' + len(item.width) + ';height:' + len(item.height) + ';';
    var style = styleCss(item);

    if (item.kind === 'line') {
      return '<div style="' + item.lineCss + '"></div>';
    }
    if (item.kind === 'rect') {
      var border = 'border:' + item.borderWidth + 'px ' + (item.borderStyle || 'solid') + ' ' +
        (item.color || '#000') + ';';
      return '<div style="' + pos + border + '"></div>';
    }
    if (item.kind === 'text') {
      var align = Number((item.style || {}).Alignment);
      var alignCss = align === 2 ? 'text-align:center;' : (align === 3 ? 'text-align:right;' : '');
      return '<div style="' + pos + 'line-height:1;' + alignCss + angleCss(item) + '">' +
        '<span style="display:inline-block;white-space:pre-wrap;' + style + '">' +
        esc(item.content) + '</span></div>';
    }
    if (item.kind === 'image') {
      var src = imageSrc(item.content);
      if (!src) {
        return '<div style="' + pos + 'border:1px dashed #999;font-size:8pt;color:#555;' +
          'display:flex;align-items:center;justify-content:center;">图片</div>';
      }
      return '<div style="' + pos + '"><img src="' + attr(src) +
        '" style="width:100%;height:100%;object-fit:fill;"></div>';
    }
    if (item.kind === 'ellipse') {
      var ellipseBorder = 'border:' + item.borderWidth + 'px ' + (item.borderStyle || 'solid') + ' ' +
        (item.color || '#000') + ';border-radius:50%;box-sizing:border-box;';
      return '<div style="' + pos + ellipseBorder + '"></div>';
    }
    if (item.kind === 'barcode') {
      return '<div style="' + pos + '">' + barcodeHtml(item.barcodeType, item.content) + '</div>';
    }
    // htm / table 直接作为 HTML 片段插入
    return '<div style="' + pos + style + angleCss(item) + '">' + (item.content || '') + '</div>';
  }

  /* ---------------- 页面合成 ---------------- */

  function buildPageHtml(items, widthMm, heightMm) {
    var css =
      'html,body{margin:0;padding:0;background:#fff;}' +
      '@font-face{font-family:"华文细黑";src:url("http://localhost:8000/fonts/STXIHEI.woff2") format("woff2"),url("file:///android_asset/fonts/STXIHEI.woff2") format("woff2");}' +
      '@font-face{font-family:"STXihei";src:url("http://localhost:8000/fonts/STXIHEI.woff2") format("woff2"),url("file:///android_asset/fonts/STXIHEI.woff2") format("woff2");}' +
      '@font-face{font-family:"SimSun";src:url("http://localhost:8000/fonts/SIMSUN.woff2") format("woff2");}' +
      '@font-face{font-family:"宋体";src:url("http://localhost:8000/fonts/SIMSUN.woff2") format("woff2");}' +
      '.pg{position:relative;width:' + widthMm + 'mm;height:' + heightMm + 'mm;' +
      'overflow:hidden;background:#fff;font-size:9pt;font-family:"SimSun","宋体","Noto Serif CJK SC","Songti SC",serif;}' +
      'table{border-collapse:collapse;}' +
      'img{max-width:none;}' +
      '@page{size:' + widthMm + 'mm ' + heightMm + 'mm;margin:0;}';
    var body = '';
    for (var i = 0; i < items.length; i++) body += renderItem(items[i]);
    return '<!DOCTYPE html><html><head><meta charset="utf-8"><style>' + css +
      '</style></head><body><div class="pg">' + body + '</div></body></html>';
  }

  function flushPage() {
    if (!job || !job.items.length) return;
    var width = job.pageW;
    var height = job.pageH;
    if (job.orient === 2 && width < height) {
      var swap = width;
      width = height;
      height = swap;
    }
    job.pages.push({
      w: width,
      h: height,
      html: buildPageHtml(job.items, width, height)
    });
    job.items = [];
  }

  function capture(reason) {
    if (!job) {
      log('warn', 'CAPTURE_EMPTY_JOB', reason);
      return false;
    }
    var current = job;
    flushPage();
    if (!current.pages.length) {
      log('warn', 'CAPTURE_NO_PAGE', reason);
      return false;
    }
    var payload = {
      name: current.name,
      created: current.created,
      pages: current.pages,
      reason: reason,
      calls: logs.slice(-300)
    };
    log('capture', reason, { pages: current.pages.length, name: current.name });
    post('/lodop/capture', JSON.stringify(payload));
    job = null;
    return true;
  }

  /* ---------------- 兼容 API ---------------- */

  var PAGE_NAMES = {
    'A4': [210, 297],
    'A5': [148, 210],
    'A3': [297, 420],
    'B5': [176, 250],
    'LETTER': [215.9, 279.4],
    '80MM': [80, 297]
  };

  var API = {
    CVERSION: VERSION,
    VERSION: VERSION,
    OFFLINE: false,

    PRINT_INIT: function (name) {
      job = createJob(name);
      return true;
    },
    PRINT_INITA: function (top, left, width, height, name) {
      job = createJob(name);
      var w = mmValue(width);
      var h = mmValue(height);
      if (w > 0 && h > 0) {
        job.pageW = w;
        job.pageH = h;
      }
      return true;
    },
    SET_PRINT_PAGESIZE: function (orient, width, height, name) {
      var current = ensureJob();
      current.orient = Number(orient) || 1;
      var w = mmValue(width);
      var h = mmValue(height);
      if (w > 0 && h > 0) {
        current.pageW = w;
        current.pageH = h;
      } else if (name) {
        var preset = PAGE_NAMES[String(name).toUpperCase()];
        if (preset) {
          current.pageW = preset[0];
          current.pageH = preset[1];
        }
      }
      return true;
    },
    NEWPAGE: function () {
      flushPage();
      return true;
    },
    NEWPAGEA: function () {
      flushPage();
      return true;
    },
    SET_PRINT_STYLE: function (key, value) {
      ensureJob().style[key] = value;
      return true;
    },
    SET_PRINT_STYLEA: function (index, key, value) {
      var current = ensureJob();
      var target = Number(index) === 0
        ? current.items[current.items.length - 1]
        : current.items[Number(index) - 1];
      if (!target) return false;
      if (key === 'Top' || key === 'Left' || key === 'Width' || key === 'Height') {
        target[key.charAt(0).toLowerCase() + key.slice(1)] = value;
      } else {
        target.style[key] = value;
      }
      return true;
    },
    ADD_PRINT_TEXT: function (top, left, width, height, text) {
      var current = ensureJob();
      var index = addItem('text', top, left, width, height, text);
      copyDefaultStyle(current, index);
      return index;
    },
    ADD_PRINT_HTM: function (top, left, width, height, html) {
      var current = ensureJob();
      var index = addItem('htm', top, left, width, height, html);
      copyDefaultStyle(current, index);
      return index;
    },
    ADD_PRINT_TABLE: function (top, left, width, height, html) {
      var current = ensureJob();
      var index = addItem('table', top, left, width, height, html);
      copyDefaultStyle(current, index);
      return index;
    },
    ADD_PRINT_URL: function (top, left, width, height, url) {
      var current = ensureJob();
      var index = addItem('htm', top, left, width, height,
        '<iframe src="' + attr(url) + '" style="width:100%;height:100%;border:0;"></iframe>');
      copyDefaultStyle(current, index);
      return index;
    },
    ADD_PRINT_IMAGE: function (top, left, width, height, image) {
      var current = ensureJob();
      var index = addItem('image', top, left, width, height, image);
      copyDefaultStyle(current, index);
      return index;
    },
    ADD_PRINT_ELLIPSE: function (top, left, width, height, lineStyle, lineWidth, color) {
      var current = ensureJob();
      var index = addItem('ellipse', top, left, width, height, '', {
        borderWidth: Math.max(1, parseFloat(lineWidth) || 1),
        borderStyle: lineStyleNumberToCss(lineStyle),
        color: color || '#000'
      });
      copyDefaultStyle(current, index);
      return index;
    },
    ADD_PRINT_BARCODE: function (top, left, width, height, type, value) {
      var current = ensureJob();
      var index = addItem('barcode', top, left, width, height, value, { barcodeType: type });
      copyDefaultStyle(current, index);
      return index;
    },
    ADD_PRINT_LINE: function (top1, left1, top2, left2, lineStyle, lineWidth, color) {
      var current = ensureJob();
      var css = lineCss(top1, left1, top2, left2, lineWidth, color);
      addItem('line', 0, 0, 0, 0, '', { lineCss: css });
      return current.items.length;
    },
    ADD_PRINT_RECT: function (top, left, width, height, lineStyle, lineWidth, color) {
      var current = ensureJob();
      var index = addItem('rect', top, left, width, height, '', {
        borderWidth: Math.max(1, parseFloat(lineWidth) || 1),
        borderStyle: lineStyleNumberToCss(lineStyle),
        color: color || '#000'
      });
      copyDefaultStyle(current, index);
      return index;
    },
    ADD_PRINT_SHAPE: function (shape, top, left, width, height, lineStyle, lineWidth, color) {
      return API.ADD_PRINT_RECT(top, left, width, height, lineStyle, lineWidth, color);
    },
    PREVIEW: function () {
      return capture('preview');
    },
    PRINT: function () {
      return capture('print');
    },
    PRINT_DESIGN: function () {
      return capture('design');
    },
    SET_PRINTER_INDEX: function (index) {
      ensureJob().printerIndex = Number(index) || 0;
      return true;
    },
    SET_PRINTER_INDEXA: function (index) {
      ensureJob().printerIndex = Number(index) || 0;
      return true;
    },
    SELECT_PRINTER: function () {
      return true;
    },
    GET_PRINTER_COUNT: function () {
      return 1;
    },
    GET_PRINTER_NAME: function () {
      return '虚拟打印';
    },
    GET_PRINTER_NAME_SEL: function () {
      return '虚拟打印';
    },
    GET_PAGESIZES_LIST: function () {
      return 'A4|A5';
    },
    SET_PRINT_COPIES: function (count) {
      ensureJob().copies = Number(count) || 1;
      return true;
    },
    GET_PRINT_COPIES: function () {
      return job ? job.copies : 1;
    },
    SET_PRINT_MODE: function () { return true; },
    SET_SHOW_MODE: function () { return true; },
    SET_LICENSES: function () { return true; },
    GET_VALUE: function () { return ''; },
    SET_SAVE_MODE: function () { return true; },
    WRITE_FILE: function () { return true; },
    SEND_PRINT_RAWDATA: function () { return true; },
    BASE64_ENCODE: function () { return ''; }
  };

  function copyDefaultStyle(current, index) {
    var item = current.items[index - 1];
    if (!item) return;
    for (var key in current.style) {
      if (Object.prototype.hasOwnProperty.call(current.style, key)) {
        item.style[key] = current.style[key];
      }
    }
  }

  function lineStyleNumberToCss(value) {
    var number = Number(value);
    if (number === 1) return 'dashed';
    if (number === 2) return 'dotted';
    return 'solid';
  }

  /* 未实现的指令统一走兜底：记日志、返回 0，避免页面脚本报错 */
  var LODOP;
  if (typeof Proxy === 'function') {
    LODOP = new Proxy(API, {
      get: function (target, prop) {
        if (prop in target) return target[prop];
        if (typeof prop !== 'string') return undefined;
        if (prop === 'then' || prop === 'toJSON') return undefined;
        var stub = function () {
          var args = [];
          for (var i = 0; i < arguments.length; i++) args.push(clip(arguments[i]));
          log('unknown', prop, args);
          return 0;
        };
        target[prop] = stub;
        return stub;
      },
      set: function (target, prop, value) {
        target[prop] = value;
        return true;
      }
    });
  } else {
    LODOP = API;
  }

  window.LODOP = LODOP;
  window.CLODOP = LODOP;
  window.CLODOP_OB = LODOP;
  window.getCLodop = function () {
    return LODOP;
  };
  window.__VIRTUAL_LODOP__ = '2.9';

  log('init', 'CLodopfuncs loaded', { href: location.href, ua: navigator.userAgent });
})();

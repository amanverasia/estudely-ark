/*
 * Estudely Ark — check a file's SHA-256 in the browser.
 *
 * Nothing here touches the network. A chosen file is read with File.slice() in
 * small chunks and hashed with the incremental SHA-256 below, so memory use is
 * bounded even for multi-GB files. No Web Crypto, no external code.
 */
(function (root) {
  'use strict';

  /* ---------------------------------------------------------------------- *
   * SHA-256 (FIPS 180-4)
   * ---------------------------------------------------------------------- */

  var K = new Uint32Array([
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5,
    0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
    0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc,
    0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
    0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
    0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3,
    0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
    0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
    0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ]);

  function rotr(value, bits) {
    return (value >>> bits) | (value << (32 - bits));
  }

  function Sha256() {
    this.h = new Uint32Array([
      0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
      0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19
    ]);
    this.w = new Uint32Array(64);
    this.block = new Uint8Array(64);
    this.blockLength = 0;
    this.bytesHashed = 0;
    this.finished = false;
  }

  // Process one 64-byte block starting at bytes[offset].
  Sha256.prototype._compress = function (bytes, offset) {
    var w = this.w;
    var i;

    for (i = 0; i < 16; i++, offset += 4) {
      w[i] = (bytes[offset] << 24) |
        (bytes[offset + 1] << 16) |
        (bytes[offset + 2] << 8) |
        bytes[offset + 3];
    }
    for (i = 16; i < 64; i++) {
      var x = w[i - 15];
      var y = w[i - 2];
      w[i] = (w[i - 16] +
        (rotr(x, 7) ^ rotr(x, 18) ^ (x >>> 3)) +
        w[i - 7] +
        (rotr(y, 17) ^ rotr(y, 19) ^ (y >>> 10))) | 0;
    }

    var a = this.h[0];
    var b = this.h[1];
    var c = this.h[2];
    var d = this.h[3];
    var e = this.h[4];
    var f = this.h[5];
    var g = this.h[6];
    var h = this.h[7];

    for (i = 0; i < 64; i++) {
      var s1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
      var ch = (e & f) ^ (~e & g);
      var t1 = (h + s1 + ch + K[i] + w[i]) | 0;
      var s0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
      var maj = (a & b) ^ (a & c) ^ (b & c);
      var t2 = (s0 + maj) | 0;

      h = g;
      g = f;
      f = e;
      e = (d + t1) | 0;
      d = c;
      c = b;
      b = a;
      a = (t1 + t2) | 0;
    }

    this.h[0] = (this.h[0] + a) | 0;
    this.h[1] = (this.h[1] + b) | 0;
    this.h[2] = (this.h[2] + c) | 0;
    this.h[3] = (this.h[3] + d) | 0;
    this.h[4] = (this.h[4] + e) | 0;
    this.h[5] = (this.h[5] + f) | 0;
    this.h[6] = (this.h[6] + g) | 0;
    this.h[7] = (this.h[7] + h) | 0;
  };

  // Add bytes, of any length, to the hash.
  Sha256.prototype.update = function (data) {
    if (this.finished) {
      throw new Error('SHA-256: digest() has already been called');
    }
    if (!(data instanceof Uint8Array)) {
      if (data && typeof data.byteLength === 'number' && data.buffer) {
        data = new Uint8Array(data.buffer, data.byteOffset || 0, data.byteLength);
      } else {
        throw new TypeError('SHA-256: update() needs a Uint8Array');
      }
    }

    var pos = 0;
    var len = data.length;
    this.bytesHashed += len;

    if (this.blockLength > 0) {
      while (pos < len && this.blockLength < 64) {
        this.block[this.blockLength++] = data[pos++];
      }
      if (this.blockLength === 64) {
        this._compress(this.block, 0);
        this.blockLength = 0;
      }
    }

    while (pos + 64 <= len) {
      this._compress(data, pos);
      pos += 64;
    }

    while (pos < len) {
      this.block[this.blockLength++] = data[pos++];
    }

    return this;
  };

  // Finish the hash and return the 32-byte digest.
  Sha256.prototype.digest = function () {
    if (this.finished) {
      throw new Error('SHA-256: digest() can only be called once');
    }
    this.finished = true;

    // Message length in bits, as a 64-bit big-endian number. Splitting it in
    // two keeps it correct for files larger than 4 GB.
    var bitsHigh = Math.floor(this.bytesHashed / 0x20000000) >>> 0;
    var bitsLow = ((this.bytesHashed >>> 0) * 8) >>> 0;

    var buffer = this.block;
    var len = this.blockLength;
    buffer[len++] = 0x80;

    if (len > 56) {
      while (len < 64) {
        buffer[len++] = 0;
      }
      this._compress(buffer, 0);
      len = 0;
    }
    while (len < 56) {
      buffer[len++] = 0;
    }

    buffer[56] = bitsHigh >>> 24;
    buffer[57] = bitsHigh >>> 16;
    buffer[58] = bitsHigh >>> 8;
    buffer[59] = bitsHigh;
    buffer[60] = bitsLow >>> 24;
    buffer[61] = bitsLow >>> 16;
    buffer[62] = bitsLow >>> 8;
    buffer[63] = bitsLow;
    this._compress(buffer, 0);
    this.blockLength = 0;

    var out = new Uint8Array(32);
    for (var i = 0; i < 8; i++) {
      var value = this.h[i];
      out[i * 4] = value >>> 24;
      out[i * 4 + 1] = value >>> 16;
      out[i * 4 + 2] = value >>> 8;
      out[i * 4 + 3] = value;
    }
    return out;
  };

  function toHex(bytes) {
    var hex = '';
    for (var i = 0; i < bytes.length; i++) {
      hex += (bytes[i] < 16 ? '0' : '') + bytes[i].toString(16);
    }
    return hex;
  }

  function sha256Bytes(bytes) {
    return new Sha256().update(bytes).digest();
  }

  function sha256Hex(bytes) {
    return toHex(sha256Bytes(bytes));
  }

  var api = {
    Sha256: Sha256,
    sha256Bytes: sha256Bytes,
    sha256Hex: sha256Hex
  };

  if (typeof module === 'object' && module.exports) {
    module.exports = api;
    return;
  }

  root.ArkVerify = api;

  /* ---------------------------------------------------------------------- *
   * Page control
   * ---------------------------------------------------------------------- */

  var CHUNK_SIZE = 2 * 1024 * 1024; // 2 MiB per read; keeps memory bounded.

  function formatBytes(number) {
    if (!number) return '0 B';
    var units = ['B', 'kB', 'MB', 'GB', 'TB'];
    var i = 0;
    while (number >= 1000 && i < units.length - 1) {
      number /= 1000;
      i++;
    }
    return (i === 0 ? String(number) : number.toFixed(number >= 100 ? 0 : 1)) + ' ' + units[i];
  }

  function readBlob(blob) {
    if (typeof blob.arrayBuffer === 'function') {
      return blob.arrayBuffer();
    }
    return new Promise(function (resolve, reject) {
      var reader = new window.FileReader();
      reader.onload = function () {
        resolve(reader.result);
      };
      reader.onerror = function () {
        reject(reader.error || new Error('the file could not be read'));
      };
      reader.readAsArrayBuffer(blob);
    });
  }

  function canReadFiles() {
    return typeof window.File === 'function' &&
      typeof window.Blob === 'function' &&
      typeof window.Blob.prototype.slice === 'function' &&
      (typeof window.Blob.prototype.arrayBuffer === 'function' ||
        typeof window.FileReader === 'function');
  }

  function init() {
    var input = document.getElementById('check-file');
    var drop = document.getElementById('check-drop');
    var expected = document.getElementById('check-expected');
    var fileInfo = document.getElementById('check-file-info');
    var progress = document.getElementById('check-progress');
    var progressText = document.getElementById('check-progress-text');
    var status = document.getElementById('check-status');
    var hashWrap = document.getElementById('check-hash-wrap');
    var hashOut = document.getElementById('check-hash');
    var stopButton = document.getElementById('check-stop');
    var checker = document.getElementById('checker');

    if (!input || !drop || !expected || !fileInfo || !progress || !progressText ||
        !status || !hashWrap || !hashOut || !stopButton || !checker) {
      return;
    }

    var run = 0;
    var busy = false;
    var lastHash = '';

    function setStatus(text, kind) {
      status.textContent = text;
      status.className = 'check-status' + (kind ? ' ' + kind : '');
    }

    function resetResults() {
      lastHash = '';
      hashOut.textContent = '';
      hashWrap.hidden = true;
      fileInfo.textContent = '';
      fileInfo.hidden = true;
      progress.value = 0;
      progress.hidden = true;
      progressText.textContent = '';
      progressText.hidden = true;
      setStatus('');
    }

    function finishBusy() {
      busy = false;
      stopButton.hidden = true;
    }

    function showComparison() {
      if (!lastHash) return;

      var normalized = expected.value.replace(/\s+/g, '').toLowerCase();
      if (!normalized) {
        setStatus('SHA-256 computed. Compare it with the value for this file in MANIFEST.tsv.');
        return;
      }
      if (!/^[0-9a-f]{64}$/.test(normalized)) {
        setStatus('The expected SHA-256 should be 64 hexadecimal characters (0-9, a-f).', 'bad');
        return;
      }
      if (normalized === lastHash) {
        setStatus('Match. This file has the expected SHA-256.', 'ok');
      } else {
        setStatus('No match. This file has a different SHA-256 from the expected value.', 'bad');
      }
    }

    async function checkFile(file, token) {
      var hash = new Sha256();
      var offset = 0;
      var total = file.size;

      try {
        while (offset < total) {
          var end = Math.min(offset + CHUNK_SIZE, total);
          var buffer = await readBlob(file.slice(offset, end));
          if (token !== run) return;

          hash.update(new Uint8Array(buffer));
          offset = end;

          var percent = total ? Math.floor((offset / total) * 100) : 100;
          progress.value = percent;
          progressText.textContent = formatBytes(offset) + ' of ' + formatBytes(total) + ' (' + percent + '%)';
        }

        var digest = hash.digest();
        if (token !== run) return;

        lastHash = toHex(digest);
        progress.value = 100;
        progress.hidden = true;
        progressText.hidden = true;
        hashOut.textContent = lastHash;
        hashWrap.hidden = false;
        finishBusy();
        showComparison();
      } catch (error) {
        if (token !== run) return;

        progress.hidden = true;
        progressText.hidden = true;
        finishBusy();
        setStatus('Could not read this file: ' +
          (error && error.message ? error.message : 'unknown error') +
          '. Try again, or use Verify.bat on Windows or sh Verify.sh on Mac and Linux.', 'bad');
      }
    }

    function chooseFile(file) {
      if (!file) return;

      run++;
      var token = run;

      resetResults();
      fileInfo.textContent = file.name + ' \u00b7 ' + formatBytes(file.size);
      fileInfo.hidden = false;
      progress.value = 0;
      progress.hidden = false;
      progressText.textContent = '0 of ' + formatBytes(file.size) + ' (0%)';
      progressText.hidden = false;
      stopButton.hidden = false;
      busy = true;
      setStatus('Hashing ' + file.name + ' (' + formatBytes(file.size) + ')...');

      checkFile(file, token);
    }

    if (!canReadFiles()) {
      input.disabled = true;
      expected.disabled = true;
      setStatus('This browser cannot read local files from a page. Use Verify.bat on Windows or sh Verify.sh on Mac and Linux to check the pack.', 'bad');
      return;
    }

    input.addEventListener('change', function () {
      var file = input.files && input.files[0];
      // Clear the picker so choosing the same file again still fires "change".
      input.value = '';
      chooseFile(file);
    });

    var dragDepth = 0;
    drop.addEventListener('dragenter', function (event) {
      event.preventDefault();
      dragDepth++;
      drop.classList.add('dragover');
    });
    drop.addEventListener('dragover', function (event) {
      event.preventDefault();
      if (event.dataTransfer) event.dataTransfer.dropEffect = 'copy';
    });
    drop.addEventListener('dragleave', function () {
      dragDepth--;
      if (dragDepth <= 0) {
        dragDepth = 0;
        drop.classList.remove('dragover');
      }
    });
    drop.addEventListener('drop', function (event) {
      event.preventDefault();
      dragDepth = 0;
      drop.classList.remove('dragover');
      var files = event.dataTransfer && event.dataTransfer.files;
      chooseFile(files && files[0]);
    });

    expected.addEventListener('input', function () {
      if (!busy && lastHash) showComparison();
    });

    stopButton.addEventListener('click', function () {
      if (!busy) return;
      run++;
      progress.hidden = true;
      progressText.hidden = true;
      finishBusy();
      setStatus('Stopped before the hash was finished.');
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})(typeof globalThis !== 'undefined' ? globalThis : this);

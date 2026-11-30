import React, { useState, useEffect, useRef } from 'react';
import { useNavigate } from 'react-router-dom';
import { Toast } from '../../components/ui/Toast';
import { CheckCircle2, Camera, AlertCircle, Loader2, QrCode, ImageUp, CalendarCheck } from 'lucide-react';
import { Html5Qrcode } from 'html5-qrcode';
import { checkinQrApi } from '../../api/checkinApi';
import { getErrorMessage } from '../../api/errorMessages';

interface ScanResultState {
  status: 'SUCCESS' | 'ERROR';
  msg?: string;
  bookingId?: string;
  roomCode?: string;
  checkInTime?: string;
  student?: {
    studentCode: string;
    studentName: string;
  };
  checkedInCount?: number;
  totalMembers?: number;
}

export const QRScannerPage: React.FC = () => {
  const navigate = useNavigate();
  const [toastMessage, setToastMessage] = useState<string | null>(null);
  const [toastType, setToastType] = useState<'success' | 'error'>('success');
  const [isScanning, setIsScanning] = useState(false);
  const [hasCamera, setHasCamera] = useState<boolean | null>(null);
  const [camError, setCamError] = useState<string | null>(null);
  const [isLoading, setIsLoading] = useState(false);

  const [scanResult, setScanResult] = useState<ScanResultState | null>(null);

  const scannerRef = useRef<Html5Qrcode | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const scanRegionId = 'qr-reader';
  const fileScanRegionId = 'qr-file-reader';

  useEffect(() => {
    Html5Qrcode.getCameras()
      .then((devices) => {
        if (devices && devices.length) {
          setHasCamera(true);
        } else {
          setHasCamera(false);
          setCamError('Không tìm thấy camera trên thiết bị này. Bạn có thể chọn ảnh mã QR phòng để quét.');
        }
      })
      .catch(() => {
        setHasCamera(false);
        setCamError('Trình duyệt không hỗ trợ hoặc bạn đã từ chối quyền truy cập camera. Bạn có thể chọn ảnh mã QR phòng để quét.');
      });
  }, []);

  const startScanner = () => {
    if (!hasCamera) return;
    setIsScanning(true);
    setScanResult(null);
    setCamError(null);

    setTimeout(() => {
      const html5QrCode = new Html5Qrcode(scanRegionId);
      scannerRef.current = html5QrCode;

      html5QrCode
        .start(
          { facingMode: 'environment' },
          { fps: 10, qrbox: { width: 250, height: 250 } },
          (decodedText) => {
            html5QrCode.stop().then(() => {
              setIsScanning(false);
              scannerRef.current = null;
              processQRCode(decodedText);
            });
          },
          () => {}
        )
        .catch((err) => {
          setIsScanning(false);
          setCamError('Lỗi khi khởi động camera: ' + err);
        });
    }, 100);
  };

  const stopScanner = () => {
    if (scannerRef.current) {
      scannerRef.current
        .stop()
        .then(() => {
          setIsScanning(false);
          scannerRef.current = null;
        })
        .catch((err) => console.error(err));
    } else {
      setIsScanning(false);
    }
  };

  const handleScanImageFile = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;

    setScanResult(null);
    setIsLoading(true);
    try {
      const html5QrCode = new Html5Qrcode(fileScanRegionId);
      const decodedText = await html5QrCode.scanFile(file, false);
      html5QrCode.clear();
      await processQRCode(decodedText, true);
    } catch (err) {
      setIsLoading(false);
      const msg = 'Không đọc được mã QR từ ảnh đã chọn. Vui lòng chọn đúng ảnh mã QR tĩnh của phòng.';
      setToastType('error');
      setToastMessage(msg);
      setScanResult({ status: 'ERROR', msg });
    }
  };

  useEffect(() => {
    return () => {
      if (scannerRef.current) {
        scannerRef.current.stop().catch(() => {});
        scannerRef.current = null;
      }
    };
  }, []);

  const processQRCode = async (code: string, keepLoadingState = false) => {
    if (!code.trim() || (isLoading && !keepLoadingState)) return;
    setIsLoading(true);

    try {
      const now = new Date();
      const tzOffset = 7 * 60;
      const localTime = new Date(now.getTime() + tzOffset * 60 * 1000);
      const scannedAt = localTime.toISOString().replace('Z', '+07:00');

      const res = await checkinQrApi({
        qrData: code.trim(),
        scannedAt,
        deviceLocation: 'Browser Client',
      });

      if (res.success && res.data) {
        setToastType('success');
        setToastMessage(res.message);
        setScanResult({
          status: 'SUCCESS',
          bookingId: res.data.bookingId,
          roomCode: res.data.roomCode,
          checkInTime: res.data.checkInTime || now.toLocaleTimeString('vi-VN'),
          student: res.data.student,
          checkedInCount: res.data.checkedInCount,
          totalMembers: res.data.totalMembers,
          msg: res.message || 'Check-in nhận phòng thành công',
        });
      } else {
        const errorMsg = getErrorMessage(res);
        setToastType('error');
        setScanResult({ status: 'ERROR', msg: errorMsg });
        setToastMessage(errorMsg);
      }
    } catch (err) {
      const msg = getErrorMessage(err);
      setToastType('error');
      setToastMessage(msg);
      setScanResult({ status: 'ERROR', msg });
    } finally {
      setIsLoading(false);
    }
  };

  return (
    <div className="max-w-xl mx-auto px-4 py-8 space-y-6">
      {/* Container ẩn phục vụ giải mã QR từ file ảnh */}
      <div id={fileScanRegionId} className="hidden" />
      <input
        ref={fileInputRef}
        type="file"
        accept="image/*"
        onChange={handleScanImageFile}
        className="hidden"
      />

      <div className="text-center space-y-2">
        <h1 className="text-2xl font-black text-slate-900">Quét Mã QR Nhận Phòng</h1>
        <p className="text-xs text-slate-500 font-medium">
          Quét mã QR tĩnh dán tại cửa phòng bằng camera hoặc chọn ảnh QR của phòng để xác thực nhận phòng (từ sớm 15 phút đến trễ 15 phút so với giờ đặt).
        </p>
      </div>

      <div className="bg-slate-900 rounded-3xl p-6 text-white text-center shadow-2xl relative overflow-hidden border-4 border-slate-800 min-h-[350px] flex flex-col justify-center items-center">
        {isLoading ? (
          <div className="flex flex-col items-center justify-center">
            <Loader2 className="w-12 h-12 text-blue-500 animate-spin mb-4" />
            <p className="text-sm font-bold">Đang xác thực mã QR và đơn đặt phòng...</p>
          </div>
        ) : scanResult ? (
          <div className="flex flex-col items-center justify-center space-y-4 max-w-md">
            {scanResult.status === 'ERROR' ? (
              <>
                <AlertCircle className="w-16 h-16 text-rose-500 mb-2" />
                <h3 className="text-lg font-bold text-rose-400">Check-in thất bại</h3>
                <p className="text-sm text-slate-300 px-4">{scanResult.msg}</p>
                <div className="mt-4 flex flex-wrap gap-2 justify-center">
                  {hasCamera && (
                    <button
                      onClick={() => {
                        setScanResult(null);
                        startScanner();
                      }}
                      className="px-5 py-2.5 rounded-xl bg-slate-800 hover:bg-slate-700 border border-slate-700 font-bold text-xs transition-colors"
                    >
                      Quét lại bằng camera
                    </button>
                  )}
                  <button
                    onClick={() => {
                      setScanResult(null);
                      fileInputRef.current?.click();
                    }}
                    className="px-5 py-2.5 rounded-xl bg-blue-600 hover:bg-blue-700 text-white font-bold text-xs transition-colors flex items-center gap-1.5"
                  >
                    <ImageUp className="w-4 h-4" /> Chọn ảnh QR khác
                  </button>
                </div>
              </>
            ) : (
              <>
                <CheckCircle2 className="w-16 h-16 text-emerald-400 mb-2" />
                <h3 className="text-lg font-bold text-emerald-400">
                  Nhận phòng thành công!
                </h3>
                <p className="text-sm text-slate-200">
                  Sinh viên: <strong className="text-white">{scanResult.student?.studentName}</strong>
                  {scanResult.student?.studentCode ? ` (${scanResult.student.studentCode})` : ''}
                </p>
                <p className="text-sm text-slate-300">
                  Phòng: <strong className="text-white">{scanResult.roomCode}</strong>
                </p>
                <p className="text-xs text-slate-400">Thời gian check-in: {scanResult.checkInTime}</p>

                <div className="mt-4 flex flex-wrap gap-2 justify-center">
                  <button
                    onClick={() => navigate('/my-bookings')}
                    className="px-5 py-2.5 rounded-xl bg-emerald-600 hover:bg-emerald-700 text-white font-bold text-xs transition-colors flex items-center gap-1.5 shadow-lg shadow-emerald-500/20"
                  >
                    <CalendarCheck className="w-4 h-4" /> Xem lịch đặt của tôi
                  </button>
                  <button
                    onClick={() => setScanResult(null)}
                    className="px-5 py-2.5 rounded-xl bg-slate-800 hover:bg-slate-700 border border-slate-700 text-white font-bold text-xs transition-colors"
                  >
                    Quét phòng khác
                  </button>
                </div>
              </>
            )}
          </div>
        ) : isScanning ? (
          <div className="w-full flex flex-col items-center">
            <div
              id={scanRegionId}
              className="w-full max-w-[300px] overflow-hidden rounded-xl bg-black border-2 border-slate-700"
            ></div>
            <button
              onClick={stopScanner}
              className="mt-6 px-6 py-2 rounded-xl bg-rose-600 hover:bg-rose-700 text-white font-bold text-xs transition-colors"
            >
              Hủy quét
            </button>
          </div>
        ) : (
          <div className="flex flex-col items-center">
            <div className="w-60 h-60 mx-auto rounded-2xl border-2 border-dashed border-slate-700 flex flex-col items-center justify-center bg-slate-950/60 mb-6">
              <QrCode className="w-16 h-16 text-slate-600 mb-4" />
              <span className="text-xs font-semibold text-slate-400 px-6">
                Hướng camera vào mã QR tại cửa phòng hoặc tải ảnh QR lên
              </span>
            </div>

            {camError && (
              <div className="mb-4 text-xs font-semibold text-rose-400 bg-rose-950/50 px-4 py-2 rounded-lg border border-rose-900 max-w-md">
                {camError}
              </div>
            )}

            <div className="flex flex-wrap items-center justify-center gap-3">
              <button
                onClick={startScanner}
                disabled={!hasCamera}
                className="px-5 py-3 rounded-xl bg-blue-600 hover:bg-blue-700 text-white font-bold text-sm transition-all shadow-lg shadow-blue-500/20 flex items-center gap-2 disabled:opacity-50 disabled:cursor-not-allowed"
              >
                <Camera className="w-4 h-4" /> Bật Camera Quét Mã
              </button>

              <button
                onClick={() => fileInputRef.current?.click()}
                className="px-5 py-3 rounded-xl bg-slate-800 hover:bg-slate-700 border border-slate-600 text-white font-bold text-sm transition-all flex items-center gap-2"
              >
                <ImageUp className="w-4 h-4 text-emerald-400" /> Chọn Ảnh Mã QR (Demo)
              </button>
            </div>
          </div>
        )}
      </div>

      {toastMessage && (
        <Toast message={toastMessage} type={toastType} onClose={() => setToastMessage(null)} />
      )}
    </div>
  );
};

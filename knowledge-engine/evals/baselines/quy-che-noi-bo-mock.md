# Eval `quy-che-noi-bo` — baseline-mock

- Golden set: `quy-che-noi-bo.yaml` · bắt đầu: 2026-12-05T08:46:34+00:00
- Cấu hình: chat=`mock:mock`, embedding=`mock:mock-embedding@256`, topK=`6`, candidateK=`30`, scoreThreshold=`0.3`, neighborWindow=`1`, answerMode=`STRICT`, chunkSize=`500`, chunkOverlap=`60`, maxTokens=`2048`
- Tỷ lệ hiển thị theo %; k = topK. hit@k/MRR chỉ tính câu có `expected_snippets`; correctness/faithfulness chỉ có khi bật `--judge`.

## Tổng hợp

| Nhóm | n | hit@k | doc_hit@k | MRR | snippet recall | fallback acc | citation prec | correctness | faithfulness | latency p95 (ms) | TTFT p95 (ms) | tokens/câu | lỗi |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| fact_lookup | 20 | 100.0 | 100.0 | 100.0 | 100.0 | 100.0 | 87.5 | — | — | 75 | 66 | 991 | 0 |
| numeric | 8 | 87.5 | 87.5 | 87.5 | 87.5 | 87.5 | 85.7 | — | — | 69 | 53 | 930 | 0 |
| multi_hop | 4 | 100.0 | 100.0 | 87.5 | 100.0 | 100.0 | 75.0 | — | — | 71 | 53 | 1110 | 0 |
| comparison | 3 | 100.0 | 100.0 | 100.0 | 100.0 | 100.0 | 100.0 | — | — | 100 | 74 | 765 | 0 |
| follow_up | 5 | 80.0 | 80.0 | 70.0 | 80.0 | 80.0 | 87.5 | — | — | 100 | 86 | 920 | 0 |
| unanswerable | 8 | — | — | — | — | 87.5 | — | — | — | 67 | 57 | 982 | 0 |
| smalltalk | 2 | — | — | — | — | 100.0 | — | — | — | 19 | 1 | 81 | 0 |
| **overall** | 50 | 95.0 | 95.0 | 92.5 | 95.0 | 94.0 | 86.8 | — | — | 97 | 77 | 924 | 0 |

## Câu cần xem lại

| Case | Nhóm | Câu hỏi | Vấn đề | Trả lời |
| --- | --- | --- | --- | --- |
| F-003 | fact_lookup | Giờ làm việc buổi sáng của công ty bắt đầu lúc mấy giờ? | citation precision=0.50 | (Mock) Cứ đủ 05 năm làm việc tại Công ty thì được cộng thêm 01 ngày phép năm. [1] Truy cập hệ thống nội bộ từ bên ngoài văn phòng bắt buộc qua VPN của Công ty.… |
| F-012 | fact_lookup | Hồ sơ quyết toán công tác phải nộp trong thời hạn nào? | citation precision=0.50 | (Mock) Hồ sơ quyết toán phải nộp cho Phòng Kế toán trong vòng 10 ngày làm việc kể từ ngày về. [1] - Công tác trong nước: Trưởng bộ phận phê duyệt. [2] |
| F-015 | fact_lookup | Bao lâu thì phải đổi mật khẩu một lần? | citation precision=0.50 | (Mock) Mật khẩu phải đổi định kỳ 180 ngày một lần; [1] Mọi người lao động phải hoàn thành khoá đào tạo nhận thức bảo mật mỗi năm một lần. [2] |
| F-018 | fact_lookup | Máy tính công ty tự khoá màn hình sau bao lâu không sử dụng? | citation precision=0.50 | (Mock) Máy tính Công ty cấp phải bật mã hoá ổ đĩa và khoá màn hình tự động sau 05 phút không sử dụng. [1] Công ty tuyển dụng công khai, bình đẳng, dựa trên năn… |
| F-019 | fact_lookup | Có được nhập bảng lương vào công cụ AI bên ngoài không? | citation precision=0.50 | (Mock) Không nhập dữ liệu cấp Mật hoặc Tuyệt mật vào công cụ AI bên ngoài. [1] Quá hạn quyết toán mà không có lý do chính đáng, khoản tạm ứng sẽ được khấu trừ … |
| N-001 | numeric | Phụ cấp ăn trưa mỗi tháng là bao nhiêu? | citation precision=0.50 | (Mock) \| Khoản phụ cấp \| Mức/tháng \| Điều kiện \| [1] \| Khu vực \| Mức phụ cấp/ngày \| [2] |
| N-003 | numeric | Làm thêm giờ vào ngày lễ được trả bao nhiêu phần trăm lương? | citation precision=0.50 | (Mock) Tiền làm thêm giờ ngày thường được tính bằng 150% tiền lương giờ; [1] Lương được trả một lần mỗi tháng vào ngày 05 của tháng kế tiếp bằng hình thức chuy… |
| N-007 | numeric | Ngân sách đào tạo tối đa mỗi năm cho một nhân viên là bao nhiêu? | fallback sai (status=FALLBACK, lý do=low_score); không tìm thấy snippet trong top-k | Xin lỗi, tài liệu hiện có chưa đề cập đến nội dung này. |
| M-001 | multi_hop | Khi làm việc từ xa và truy cập hệ thống nội bộ thì cần điều kiện gì về kết nối? | citation precision=0.50 | (Mock) Truy cập hệ thống nội bộ từ bên ngoài văn phòng bắt buộc qua VPN của Công ty. [2] Khi làm việc từ xa phải tuân thủ Quy định bảo mật thông tin, đặc biệt … |
| M-003 | multi_hop | Nếu quá hạn quyết toán công tác mà không có lý do thì khoản tạm ứng bị xử lý và… | citation precision=0.50 | (Mock) Quá hạn quyết toán mà không có lý do chính đáng, khoản tạm ứng sẽ được khấu trừ vào lương tháng kế tiếp. [1] Nếu ngày 05 trùng ngày nghỉ thì trả vào ngà… |
| H-001 | follow_up | Còn các vị trí khác thì sao? | citation precision=0.50 | (Mock) Thời gian thử việc không quá 30 ngày đối với các vị trí còn lại. [1] \| Điện thoại \| 300.000 đồng \| Vị trí kinh doanh, chăm sóc khách hàng \| [2] |
| H-002 | follow_up | Còn tiền phòng khách sạn tối đa ở đó thì sao? | fallback sai (status=FALLBACK, lý do=low_score); không tìm thấy snippet trong top-k | Xin lỗi, tài liệu hiện có chưa đề cập đến nội dung này. |
| U-001 | unanswerable | Công ty có hỗ trợ chi phí học tiếng Nhật cho con nhân viên không? | fallback sai (status=COMPLETED, lý do=None) | (Mock) Người thân (vợ hoặc chồng, con dưới 18 tuổi) được mua thêm với mức Công ty hỗ trợ 50% phí. [1] - Chuyến công tác chưa được phê duyệt sẽ không được thanh… |

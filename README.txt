BUILD QUA GITHUB (không cần Android Studio)
1. Tạo tài khoản github.com, tạo repo mới (New repository), để Public hoặc Private đều được.
2. Giải nén file zip này trên máy, vào repo > "Add file" > "Upload files", kéo thả TẤT CẢ file và thư mục
   (nhớ cả thư mục .github) rồi bấm Commit.
3. Mở tab Actions, đợi job "Build APK" chạy xong (khoảng 5-10 phút, dấu tích xanh).
4. Vào tab Releases (cột bên phải trang repo) > bản "Bản mới nhất" > tải app-debug.apk về điện thoại và cài
   (cho phép "cài từ nguồn không rõ").
Mô hình giọng nói được tải tự động khi build, không cần làm gì thêm.
Sửa code trên GitHub xong là tự build lại APK mới.

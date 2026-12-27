#include "frame_writer.h"

#if defined(_WIN32)
#include <windows.h>
#else
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

#include <atomic>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <limits>

#include "platform.h"

namespace vlx {
namespace {

bool SizeFor(int width, int height, size_t* size, std::string* error) {
  if (width <= 0 || height <= 0 ||
      uint64_t(width) * uint64_t(height) >
          (uint64_t(std::numeric_limits<int32_t>::max()) - FrameWriter::kHeaderSize) / 4) {
    *error = "Shared memory dimensions must be positive and the mapping size must not exceed 2 GiB";
    return false;
  }
  *size = FrameWriter::kHeaderSize + size_t(width) * size_t(height) * 4;
  return true;
}

}  // namespace

FrameWriter::~FrameWriter() {
  Close();
}

#if defined(_WIN32)

// Windows implementation: CreateFileW to open or create, plus CreateFileMapping and MapViewOfFile.
// Sharing flags must allow read, write, and delete: the Java side opens the same file with
// RandomAccessFile and deletes old region files after resizing; omitting any flag triggers
// sharing-violation errors on the peer.
//
// Open with FILE_FLAG_DELETE_ON_CLOSE. On Windows, a file with an active memory mapping cannot
// be unlinked immediately, and Java provides no portable explicit unmap API (old mappings are
// released only upon GC). Deleting the file during Java close() would therefore fail, leaving
// hundreds of .shm files in the instance directory during continuous resizing. With this flag,
// the OS automatically deletes the file once all handles close, even if the host crashes.
// Java can still open it because Java specifies FILE_SHARE_DELETE.
//
// Unlike POSIX, the file handle cannot be closed right after mapping: closing the last file
// handle removes the directory entry immediately (even while a mapping view remains alive),
// whereas Java opens the new region file only after the host reports it. Keep the handle open
// until Close(), by which time Java has already opened its own handle.
constexpr DWORD kShareAll = FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE;
constexpr DWORD kFlags = FILE_ATTRIBUTE_NORMAL | FILE_FLAG_DELETE_ON_CLOSE;

bool FrameWriter::Open(const std::string& path, int width, int height, std::string* error) {
  size_t expected;
  if (!SizeFor(width, height, &expected, error)) return false;

  HANDLE file = CreateFileW(Utf8ToWide(path).c_str(), GENERIC_READ | GENERIC_WRITE, kShareAll,
                            nullptr, OPEN_EXISTING, kFlags, nullptr);
  if (file == INVALID_HANDLE_VALUE) {
    *error = "Failed to open shared memory file " + path + ": " + Win32ErrorText(GetLastError());
    return false;
  }

  LARGE_INTEGER size;
  if (!GetFileSizeEx(file, &size)) {
    *error = "Failed to get shared memory file size: " + Win32ErrorText(GetLastError());
    CloseHandle(file);
    return false;
  }
  if (size_t(size.QuadPart) != expected) {
    *error = "Shared memory file size mismatch: expected " + std::to_string(expected) +
             " bytes, actual " + std::to_string(size.QuadPart) + " bytes";
    CloseHandle(file);
    return false;
  }

  return AdoptMapping(intptr_t(file), expected, width, height, error);
}

bool FrameWriter::Recreate(const std::string& path, int width, int height, std::string* error) {
  size_t expected;
  if (!SizeFor(width, height, &expected, error)) return false;
  std::wstring wide_path = Utf8ToWide(path);

  // CREATE_NEW: the file name must not already exist. A collision indicates a region sequence
  // bug where Java may actively be reading that memory; failing is far safer than overwriting it.
  HANDLE file = CreateFileW(wide_path.c_str(), GENERIC_READ | GENERIC_WRITE, kShareAll, nullptr,
                            CREATE_NEW, kFlags, nullptr);
  if (file == INVALID_HANDLE_VALUE) {
    *error = "Failed to create shared memory file " + path + ": " + Win32ErrorText(GetLastError());
    return false;
  }
  // Extend the file to the target size. Newly extended pages read as zero, so the header
  // sequence numbers start at 0 and Java never observes garbage on initial map.
  LARGE_INTEGER size;
  size.QuadPart = LONGLONG(expected);
  if (!SetFilePointerEx(file, size, nullptr, FILE_BEGIN) || !SetEndOfFile(file)) {
    *error = "Failed to resize shared memory file: " + Win32ErrorText(GetLastError());
    CloseHandle(file);
    DeleteFileW(wide_path.c_str());
    return false;
  }

  if (!AdoptMapping(intptr_t(file), expected, width, height, error)) {
    DeleteFileW(wide_path.c_str());
    return false;
  }
  return true;
}

bool FrameWriter::AdoptMapping(intptr_t handle,
                               size_t size,
                               int width,
                               int height,
                               std::string* error) {
  HANDLE file = reinterpret_cast<HANDLE>(handle);
  HANDLE mapping = CreateFileMappingW(file, nullptr, PAGE_READWRITE, 0, 0, nullptr);
  if (mapping == nullptr) {
    *error = "Failed to create shared memory file mapping: " + Win32ErrorText(GetLastError());
    CloseHandle(file);
    return false;
  }
  void* mapped = MapViewOfFile(mapping, FILE_MAP_ALL_ACCESS, 0, 0, size);
  // The mapping object handle is no longer needed once the view is mapped; keep the file handle (see above).
  CloseHandle(mapping);
  if (mapped == nullptr) {
    *error = "Failed to map shared memory: " + Win32ErrorText(GetLastError());
    CloseHandle(file);
    return false;
  }

  Close();
  file_ = intptr_t(file);
  memory_ = static_cast<uint8_t*>(mapped);
  size_ = size;
  width_ = width;
  height_ = height;
  // The new region is zero-initialized, so reset sequence counting to match the new Java reader.
  sequence_ = 0;
  return true;
}

void FrameWriter::Close() {
  if (memory_ != nullptr) {
    UnmapViewOfFile(memory_);
    memory_ = nullptr;
    size_ = 0;
  }
  if (file_ != -1) {
    CloseHandle(reinterpret_cast<HANDLE>(file_));
    file_ = -1;
  }
  // Reset dimensions as well; see the POSIX implementation for details.
  width_ = 0;
  height_ = 0;
}

#else  // POSIX

bool FrameWriter::Open(const std::string& path, int width, int height, std::string* error) {
  size_t expected;
  if (!SizeFor(width, height, &expected, error)) return false;

  int fd = open(path.c_str(), O_RDWR);
  if (fd < 0) {
    *error = "Failed to open shared memory file " + path + ": " + strerror(errno);
    return false;
  }

  struct stat info;
  if (fstat(fd, &info) != 0) {
    *error = std::string("Failed to get shared memory file size: ") + strerror(errno);
    close(fd);
    return false;
  }
  if (size_t(info.st_size) != expected) {
    *error = "Shared memory file size mismatch: expected " + std::to_string(expected) +
             " bytes, actual " + std::to_string(info.st_size) + " bytes";
    close(fd);
    return false;
  }

  return AdoptMapping(fd, expected, width, height, error);
}

bool FrameWriter::Recreate(const std::string& path, int width, int height, std::string* error) {
  size_t expected;
  if (!SizeFor(width, height, &expected, error)) return false;

  // O_EXCL: the file name must not already exist. A collision indicates a region sequence
  // bug where Java may actively be reading that memory; failing is far safer than overwriting it.
  int fd = open(path.c_str(), O_RDWR | O_CREAT | O_EXCL, 0600);
  if (fd < 0) {
    *error = "Failed to create shared memory file " + path + ": " + strerror(errno);
    return false;
  }
  // Space allocated by ftruncate reads back as zero, so the header sequence numbers
  // naturally start at 0 and Java never observes garbage on initial map.
  if (ftruncate(fd, off_t(expected)) != 0) {
    *error = std::string("Failed to resize shared memory file: ") + strerror(errno);
    close(fd);
    unlink(path.c_str());
    return false;
  }

  if (!AdoptMapping(fd, expected, width, height, error)) {
    unlink(path.c_str());
    return false;
  }
  return true;
}

bool FrameWriter::AdoptMapping(intptr_t handle,
                               size_t size,
                               int width,
                               int height,
                               std::string* error) {
  int fd = int(handle);
  void* mapped = mmap(nullptr, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
  // Close the file descriptor once mmap succeeds; the mapping itself remains valid.
  close(fd);
  if (mapped == MAP_FAILED) {
    *error = std::string("Failed to map shared memory: ") + strerror(errno);
    return false;
  }

  Close();
  memory_ = static_cast<uint8_t*>(mapped);
  size_ = size;
  width_ = width;
  height_ = height;
  // The new region is zero-initialized, so reset sequence counting to match the new Java reader.
  sequence_ = 0;
  return true;
}

void FrameWriter::Close() {
  if (memory_ != nullptr) {
    munmap(memory_, size_);
    memory_ = nullptr;
    size_ = 0;
  }
  // Reset dimensions as well. Otherwise, closing and reopening a region at the same dimensions
  // would be mistaken for an unchanged size and skip recreation, leaving the writer dropping
  // every frame silently against an unmapped state.
  width_ = 0;
  height_ = 0;
}

#endif

// Writes a single frame. Shared across platforms once the region is mapped into memory.
void FrameWriter::Write(const void* pixels, int width, int height) {
  if (memory_ == nullptr) {
    return;
  }
  if (width != width_ || height != height_) {
    // Resize negotiation switches to the new region before notifying CEF to emit frames at the
    // new size, so a few in-flight frames may still arrive with old dimensions. Drop them rather
    // than writing mismatched dimensions or overflowing a smaller region.
    return;
  }

  volatile uint32_t* header = reinterpret_cast<volatile uint32_t*>(memory_);
  uint32_t sequence = ++sequence_;

  header[0] = sequence;                                  // Frame start sequence
  std::atomic_thread_fence(std::memory_order_release);
  memcpy(memory_ + kHeaderSize, pixels, size_t(width) * size_t(height) * 4);
  header[1] = uint32_t(width);
  header[2] = uint32_t(height);
  std::atomic_thread_fence(std::memory_order_release);
  header[3] = sequence;                                  // Frame end sequence
}

}  // namespace vlx

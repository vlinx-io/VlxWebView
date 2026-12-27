// Writer side of the frame shared memory buffer. See docs/shared-memory-layout.md for the layout;
// the reader side is FrameBuffer on the Java side.

#ifndef VLXHOST_FRAME_WRITER_H_
#define VLXHOST_FRAME_WRITER_H_

#include <cstdint>
#include <string>

namespace vlx {

// A shared memory frame region. Resizing the viewport requires a new region rather than
// reusing a single file forever: each size change creates a new file, switches over to it,
// and lets the Java side clean up the previous file once it maps the new one.
//
// Threading contract: Open, Recreate, and Write are all invoked exclusively on the CEF UI
// thread (OnPaint runs on the UI thread, and resize negotiation posts to the UI thread),
// so no internal locking is needed.
class FrameWriter {
 public:
  // Four uint32 header fields: frame start sequence, width, height, frame end sequence.
  static constexpr size_t kHeaderSize = 16;

  FrameWriter() = default;
  ~FrameWriter();

  FrameWriter(const FrameWriter&) = delete;
  FrameWriter& operator=(const FrameWriter&) = delete;

  // Maps an existing file whose size matches the expected dimensions. Used at startup:
  // the initial region is created and zero-initialized by the Java side so no stale frames
  // from previous runs can be read.
  bool Open(const std::string& path, int width, int height, std::string* error);

  // Creates a new shared memory region and switches to it upon viewport resize.
  //
  // Why not ftruncate the existing file in place: Java may be reading that mapping
  // concurrently, and shrinking an active mapping leaves accesses beyond EOF undefined
  // (e.g., SIGBUS). Creating a fresh file avoids any race -- once Java receives the resize
  // acknowledgment and maps the new region, it deletes the old file.
  //
  // The target file must not exist yet; failing on collision prevents overwriting live memory.
  bool Recreate(const std::string& path, int width, int height, std::string* error);

  // Writes a frame: increments the start sequence, copies pixels, and writes the matching
  // end sequence so the reader can detect torn reads by comparing both sequence numbers.
  void Write(const void* pixels, int width, int height);

  void Close();

  int width() const { return width_; }
  int height() const { return height_; }

 private:
  // Maps `handle` into memory and replaces the active mapping, unmapping any previous one.
  // On POSIX `handle` is a file descriptor (closed once mapped); on Windows it is an integer
  // representation of HANDLE.
  bool AdoptMapping(intptr_t handle, size_t size, int width, int height, std::string* error);

  uint8_t* memory_ = nullptr;
  size_t size_ = 0;
#if defined(_WIN32)
  // Keep the file handle open until Close(). Because the file uses FILE_FLAG_DELETE_ON_CLOSE,
  // releasing the handle early would remove the file name before Java opens it. Stored as
  // intptr_t to avoid pulling <windows.h> into the header.
  intptr_t file_ = -1;
#endif
  int width_ = 0;
  int height_ = 0;
  uint32_t sequence_ = 0;
};

}  // namespace vlx

#endif  // VLXHOST_FRAME_WRITER_H_

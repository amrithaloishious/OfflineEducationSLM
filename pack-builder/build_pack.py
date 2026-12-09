
from pathlib import Path
import fitz  # PyMuPDF

# Project folders
BASE_DIR = Path(__file__).parent
INPUT_DIR = BASE_DIR / "input"
OUTPUT_DIR = BASE_DIR / "output"


def extract_pdf_text(pdf_path):
    document = fitz.open(pdf_path)
    extracted_text = []

    for page_number, page in enumerate(document, start=1):
        text = page.get_text("text")

        if text.strip():
            extracted_text.append(
                f"\n--- Page {page_number} ---\n{text}"
            )

    document.close()
    return "\n".join(extracted_text)


def main():
    OUTPUT_DIR.mkdir(exist_ok=True)

    pdf_files = list(INPUT_DIR.glob("*.pdf"))

    if not pdf_files:
        print("No PDF files found in the input folder.")
        return

    for pdf_path in pdf_files:
        print(f"Processing: {pdf_path.name}")

        text = extract_pdf_text(pdf_path)

        output_path = OUTPUT_DIR / f"{pdf_path.stem}.txt"
        output_path.write_text(text, encoding="utf-8")

        print(f"Saved extracted text: {output_path.name}")

    print("PDF text extraction completed!")


if __name__ == "__main__":
    main()

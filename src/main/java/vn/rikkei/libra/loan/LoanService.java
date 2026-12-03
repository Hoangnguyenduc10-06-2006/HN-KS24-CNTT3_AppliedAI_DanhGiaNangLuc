package vn.rikkei.libra.loan;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.common.BadRequestException;
import vn.rikkei.libra.common.BusinessException;
import vn.rikkei.libra.common.ResourceNotFoundException;

@Service
@Transactional
public class LoanService {

    /** Mỗi lượt mượn được giữ sách 14 ngày. */
    public static final int LOAN_DAYS = 14;
    public static final int RENEW_DAYS = 7;
    public static final int MAX_RENEW_COUNT = 2;
    public static final long LATE_FEE_PER_DAY = 5_000L;

    private final LoanRepository loanRepository;
    private final BookRepository bookRepository;

    public LoanService(LoanRepository loanRepository, BookRepository bookRepository) {
        this.loanRepository = loanRepository;
        this.bookRepository = bookRepository;
    }

    public LoanResponse borrow(CreateLoanRequest req) {
        Book book = bookRepository.findById(req.bookId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sách id=" + req.bookId()));
        if (book.getAvailableCopies() <= 0) {
            throw new BusinessException(HttpStatus.CONFLICT, "NO_COPY_AVAILABLE", "Sách đã được mượn hết");
        }
        book.setAvailableCopies(book.getAvailableCopies() - 1);
        Loan loan = new Loan();
        loan.setBook(book);
        loan.setReaderEmail(req.readerEmail().trim().toLowerCase(Locale.ROOT));
        LocalDate today = LocalDate.now();
        loan.setBorrowedAt(today);
        loan.setDueDate(today.plusDays(LOAN_DAYS));
        return LoanResponse.from(loanRepository.save(loan));
    }

    public LoanResponse returnBook(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        loan.setReturnedAt(LocalDate.now());
        Book book = loan.getBook();
        book.setAvailableCopies(book.getAvailableCopies() + 1);
        return LoanResponse.from(loan);
    }

    public LoanResponse renew(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        if (loan.getDueDate().isBefore(LocalDate.now())) {
            throw new BusinessException(HttpStatus.CONFLICT, "OVERDUE", "Lượt mượn đã quá hạn, không thể gia hạn");
        }
        int renewCount = loan.getRenewCount() == null ? 0 : loan.getRenewCount();
        if (renewCount >= MAX_RENEW_COUNT) {
            throw new BusinessException(HttpStatus.CONFLICT, "RENEW_LIMIT", "Lượt mượn đã đạt giới hạn gia hạn");
        }
        loan.setDueDate(loan.getDueDate().plusDays(RENEW_DAYS));
        loan.setRenewCount(renewCount + 1);
        return LoanResponse.from(loan);
    }

    @Transactional(readOnly = true)
    public List<ReaderLoanResponse> getReaderLoans(String email, String statusFilter) {
        String normalizedFilter = parseStatusFilter(statusFilter);
        LocalDate today = LocalDate.now();
        List<Loan> loans = loanRepository.findByReaderEmailWithBookOrderByDueDateAscIdAsc(email.trim());

        return loans.stream()
                .map(loan -> toReaderLoanResponse(loan, today))
                .filter(res -> normalizedFilter == null || res.status().equals(normalizedFilter))
                .toList();
    }

    private String parseStatusFilter(String statusFilter) {
        if (statusFilter == null || statusFilter.isBlank()) {
            return null;
        }
        String normalized = statusFilter.trim().toUpperCase(Locale.ROOT);
        if (!normalized.equals("ACTIVE") && !normalized.equals("OVERDUE") && !normalized.equals("RETURNED")) {
            throw new BadRequestException("Tham số status không hợp lệ. Chỉ chấp nhận: ACTIVE, OVERDUE, RETURNED");
        }
        return normalized;
    }

    private ReaderLoanResponse toReaderLoanResponse(Loan loan, LocalDate today) {
        String status;
        long overdueDays;
        if (loan.getReturnedAt() != null) {
            status = "RETURNED";
            long diff = ChronoUnit.DAYS.between(loan.getDueDate(), loan.getReturnedAt());
            overdueDays = Math.max(0L, diff);
        } else if (loan.getDueDate().isBefore(today)) {
            status = "OVERDUE";
            overdueDays = ChronoUnit.DAYS.between(loan.getDueDate(), today);
        } else {
            status = "ACTIVE";
            overdueDays = 0L;
        }
        long lateFee = overdueDays * LATE_FEE_PER_DAY;
        int renewCount = loan.getRenewCount() == null ? 0 : loan.getRenewCount();
        return new ReaderLoanResponse(
                loan.getId(),
                loan.getBook().getId(),
                loan.getBook().getTitle(),
                loan.getBorrowedAt(),
                loan.getDueDate(),
                loan.getReturnedAt(),
                renewCount,
                status,
                overdueDays,
                lateFee
        );
    }
}
